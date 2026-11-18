import json
import time
from contextlib import contextmanager
from datetime import UTC, datetime, timedelta
from uuid import uuid4

import httpx
import jwt
import pytest
from app.config import Settings
from app.core.errors import AiError
from app.main import create_app
from app.persistence.repositories import runs
from app.security.jwks import JwksCache, get_jwks
from cryptography.hazmat.primitives.asymmetric import rsa
from fastapi.testclient import TestClient


def test_ack_transaction_replay_conflict_and_purge_deadline(monkeypatch):
    run_id, event_id = uuid4(), str(uuid4())
    state = {"row": (None, None, None), "keys": {}, "updates": 0}

    class Cursor:
        def __init__(self, row=None):
            self.row = row

        def fetchone(self):
            return self.row

    class Connection:
        def execute(self, sql, args=None):
            if "SELECT acked_at" in sql:
                return Cursor(state["row"] if args == (event_id, run_id) else None)
            if "UPDATE ai_result_outbox" in sql:
                state["row"] = (datetime.now(UTC), args[0], args[1])
                state["purge"] = state["row"][0] + timedelta(hours=args[2])
                state["updates"] += 1
            return Cursor()

    @contextmanager
    def transaction(pool):
        yield Connection()

    def find(conn, actor, operation, key, digest):
        prior = state["keys"].get(key)
        if prior and prior[0] != digest:
            raise AiError("IDEMPOTENCY_CONFLICT", 409, "Conflict")
        return prior

    def record(conn, actor, operation, key, digest, response):
        state["keys"][key] = (digest, response)

    monkeypatch.setattr(runs, "transaction", transaction)
    monkeypatch.setattr(runs, "lock_and_find", find)
    monkeypatch.setattr(runs, "record", record)
    body = {"resultEventId": event_id, "messageId": "message", "deliveryStatus": "COMMITTED"}
    args = (None, "chat-service", "key", run_id, body, Settings())
    result = runs.ack(*args)
    purge = state["purge"]
    assert result == {"resultEventId": event_id, "deliveryStatus": "COMMITTED"}
    assert runs.ack(*args) == result
    assert state["updates"] == 1 and state["purge"] == purge
    with pytest.raises(AiError) as conflict:
        runs.ack(None, "chat-service", "key", run_id,
                 body | {"deliveryStatus": "SUPPRESSED"}, Settings())
    assert conflict.value.http_status == 409
    with pytest.raises(AiError) as missing:
        runs.ack(None, "chat-service", "other", uuid4(), body, Settings())
    assert missing.value.http_status == 404


def test_ack_service_auth_and_strict_body(monkeypatch):
    monkeypatch.setenv("AUTH_ISSUER", "issuer")
    key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
    jwk = json.loads(jwt.algorithms.RSAAlgorithm.to_jwk(key.public_key())) | {"kid": "test"}
    cache = JwksCache("https://auth/jwks", transport=httpx.MockTransport(
        lambda request: httpx.Response(200, json={"keys": [jwk]})))
    app = create_app(Settings())
    app.dependency_overrides[get_jwks] = lambda: cache
    monkeypatch.setattr("app.api.internal_runs.repository_call", lambda request, fn, *args: {
        "resultEventId": args[3]["resultEventId"], "deliveryStatus": args[3]["deliveryStatus"]})
    client = TestClient(app)
    path = f"/internal/v1/runs/{uuid4()}/ack"
    body = {"resultEventId": str(uuid4()), "deliveryStatus": "SUPPRESSED"}

    def headers(typ, sub):
        token = jwt.encode({"iss": "issuer", "exp": time.time() + 300, "typ": typ,
                            "aud": "ai-service", "sub": sub}, key, algorithm="RS256",
                           headers={"kid": "test"})
        return {"Authorization": "Bearer " + token, "Idempotency-Key": "ack:1"}

    assert client.post(path, json=body).status_code == 401
    assert client.post(path, json=body,
                       headers=headers("access", "chat-service")).status_code == 401
    assert client.post(path, json=body, headers=headers("service", "other")).status_code == 403
    valid = headers("service", "chat-service")
    assert client.post(path, json=body, headers=valid).json() == body
    assert client.post(path, json=body | {"extra": 1}, headers=valid).status_code == 422
    assert client.post(path, json=body | {"deliveryStatus": "PENDING"},
                       headers=valid).status_code == 422


def test_postgres_ack_and_sweep():
    import os

    import psycopg
    from app.jobs.sweeper import sweep
    from app.persistence.migrate import MIGRATIONS_DIR, load_migrations, migrate
    from psycopg import sql
    from psycopg_pool import ConnectionPool

    dsn = os.environ.get("AI_DB_TEST_DSN")
    if not dsn:
        pytest.skip("AI_DB_TEST_DSN is not set")
    schema = "ai_ack_test_" + uuid4().hex
    with psycopg.connect(dsn, autocommit=True) as admin:
        admin.execute(sql.SQL("CREATE SCHEMA {}").format(sql.Identifier(schema)))
        try:
            admin.execute(sql.SQL("SET search_path TO {}").format(sql.Identifier(schema)))
            migrate(admin, load_migrations(MIGRATIONS_DIR))
            with ConnectionPool(dsn, kwargs={"options": f"-c search_path={schema}"}) as pool:
                run_id, event_id = uuid4(), uuid4()
                with pool.connection() as conn:
                    conn.execute(
                        "INSERT INTO ai_runs (id, turn_id, conversation_id, source_message_id, "
                        "source_service, operation_key, attempt, requester_ref, feature, "
                        "authorization_mode, status, deadline_at, correlation_id) VALUES "
                        "(%s,%s,%s,%s,'chat-service','op',1,'user','CHAT','USER',"
                        "'SUCCEEDED',now(),'corr')", (run_id, uuid4(), uuid4(), uuid4()))
                    conn.execute(
                        "INSERT INTO ai_result_outbox "
                        "(event_id, run_id, encrypted_payload, status, purge_at) "
                        "VALUES (%s,%s,%s,'PENDING',now()+interval '7 days')",
                        (event_id, run_id, b"ciphertext"))
                body = {"resultEventId": str(event_id), "messageId": "m",
                        "deliveryStatus": "COMMITTED"}
                assert runs.ack(pool, "chat-service", "k", run_id, body, Settings()) == {
                    "resultEventId": str(event_id), "deliveryStatus": "COMMITTED"}
                with pool.connection() as conn:
                    before = conn.execute("SELECT purge_at FROM ai_result_outbox").fetchone()[0]
                runs.ack(pool, "chat-service", "k", run_id, body, Settings())
                assert runs.get_run(pool, run_id)["deliveryStatus"] == "COMMITTED"
                with pool.connection() as conn:
                    assert conn.execute("SELECT purge_at FROM ai_result_outbox").fetchone()[0] == (
                        before)
                    conn.execute("UPDATE ai_result_outbox SET purge_at=now()-interval '1 second'")
                sweep(pool)
                with pool.connection() as conn:
                    row = conn.execute("SELECT encrypted_payload, ack_ref, delivery_status, "
                                       "acked_at FROM ai_result_outbox").fetchone()
                    assert bytes(row[0]) == b"" and row[1:3] == ("m", "COMMITTED") and row[3]
                    count = conn.execute("SELECT count(*) FROM ai_idempotency_keys").fetchone()[0]
                    assert count == 1
        finally:
            admin.execute(sql.SQL("DROP SCHEMA {} CASCADE").format(sql.Identifier(schema)))
