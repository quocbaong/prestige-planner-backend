import os
from uuid import uuid4

import psycopg
import pytest
from app.config import Settings
from app.main import create_app
from app.persistence.migrate import MIGRATIONS_DIR, load_migrations, migrate
from app.security.user_auth import Principal, require_user
from fastapi.testclient import TestClient
from psycopg import sql
from psycopg_pool import ConnectionPool


def test_invalid_inputs():
    app = create_app(Settings())
    app.dependency_overrides[require_user] = lambda: Principal("alice", None)
    body = {"runId": str(uuid4()), "rating": "HELPFUL"}
    with TestClient(app) as client:
        for headers, payload in (
            ({}, body),
            ({"Idempotency-Key": "bad key"}, body),
            ({"Idempotency-Key": "x" * 65}, body),
            ({"Idempotency-Key": "ok"}, {**body, "extra": 1}),
            ({"Idempotency-Key": "ok"}, {**body, "comment": "x" * 1001}),
        ):
            response = client.post("/api/v1/ai/feedback", headers=headers, json=payload)
            assert response.status_code == 422
            assert response.json()["code"] == "AI_INPUT_INVALID"
        assert client.put("/api/v1/ai/feedback", json=body).status_code == 405


def test_feedback_postgres(monkeypatch, caplog):
    dsn = os.environ.get("AI_DB_TEST_DSN")
    if not dsn:
        pytest.skip("AI_DB_TEST_DSN is not set")
    schema = "feedback_test_" + uuid4().hex
    with psycopg.connect(dsn, autocommit=True) as admin:
        admin.execute(sql.SQL("CREATE SCHEMA {} ").format(sql.Identifier(schema)))
        try:
            admin.execute(sql.SQL("SET search_path TO {}").format(sql.Identifier(schema)))
            migrate(admin, load_migrations(MIGRATIONS_DIR))
            run_id, other_id = uuid4(), uuid4()
            for run, owner in ((run_id, "alice"), (other_id, "bob")):
                admin.execute(
                    "INSERT INTO ai_runs (id, turn_id, conversation_id, source_message_id, "
                    "source_service, operation_key, attempt, requester_ref, feature, "
                    "authorization_mode, status, deadline_at, correlation_id) "
                    "VALUES (%s, %s, %s, %s, 'chat', %s, 1, %s, 'chat', "
                    "'PUBLIC_RAG', 'QUEUED', now(), 'test')",
                    (run, uuid4(), uuid4(), uuid4(), str(run), owner),
                )
            app = create_app(Settings())
            app.dependency_overrides[require_user] = lambda: Principal("alice", None)
            # The endpoint closes its pool after each request; use a fresh pool each time.
            monkeypatch.setattr(
                "app.api.public_feedback.create_pool",
                lambda settings: ConnectionPool(
                    dsn, kwargs={"options": f"-c search_path={schema}"}, open=False
                ),
            )
            raw = "email alice@example.com token sk-abcdefghijklmnop"
            body = {"runId": str(run_id), "rating": "HELPFUL", "comment": raw}
            headers = {"Idempotency-Key": "one", "X-Correlation-ID": "same"}
            with TestClient(app) as client:
                missing = client.post("/api/v1/ai/feedback", headers=headers,
                                      json={**body, "runId": str(uuid4())})
                other = client.post("/api/v1/ai/feedback", headers=headers,
                                    json={**body, "runId": str(other_id)})
                assert missing.status_code == other.status_code == 404
                assert missing.json() == other.json()
                first = client.post("/api/v1/ai/feedback", headers=headers, json=body)
                replay = client.post("/api/v1/ai/feedback", headers=headers, json=body)
                conflict = client.post("/api/v1/ai/feedback", headers=headers,
                                       json={**body, "rating": "NOT_HELPFUL"})
                updated = client.post("/api/v1/ai/feedback", headers={"Idempotency-Key": "two"},
                                      json={**body, "rating": "NOT_HELPFUL"})
                assert first.status_code == 201
                assert replay.status_code == 200 and replay.json() == first.json()
                assert conflict.status_code == 409
                assert conflict.json()["code"] == "IDEMPOTENCY_CONFLICT"
                assert updated.status_code == 200 and updated.json()["id"] == first.json()["id"]
            rows = admin.execute("SELECT comment_redacted FROM ai_feedback").fetchall()
            assert len(rows) == 1 and "alice@example.com" not in rows[0][0]
            assert "sk-abcdefghijklmnop" not in rows[0][0]
            assert admin.execute("SELECT count(*) FROM ai_feedback_audit").fetchone()[0] == 1
            assert raw not in caplog.text
        finally:
            admin.execute(sql.SQL("DROP SCHEMA {} CASCADE").format(sql.Identifier(schema)))


def test_feedback_rejects_oversized_body():
    app = create_app(Settings())
    app.dependency_overrides[require_user] = lambda: Principal("alice", None)
    with TestClient(app) as client:
        response = client.post("/api/v1/ai/feedback", content=b"x" * (1024 * 1024 + 1),
                               headers={"Content-Type": "application/json"})
    assert response.status_code == 422
    assert response.json()["code"] == "AI_INPUT_INVALID"
