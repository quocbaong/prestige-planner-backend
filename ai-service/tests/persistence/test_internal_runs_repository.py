import os
from contextlib import contextmanager
from datetime import UTC, datetime, timedelta
from uuid import uuid4

import psycopg
import pytest
from app.core.errors import AiError
from app.persistence.migrate import MIGRATIONS_DIR, load_migrations, migrate
from app.persistence.repositories import runs
from psycopg import sql
from psycopg_pool import ConnectionPool


class Result:
    def __init__(self, row=None):
        self.row = row

    def fetchone(self):
        return self.row


class FakeConnection:
    def __init__(self):
        self.keys = {}
        self.runs = []
        self.jobs = []

    def execute(self, query, params=()):
        if "SELECT request_hash" in query:
            return Result(self.keys.get(tuple(params)))
        if "count(*) FROM ai_jobs" in query:
            return Result((len(self.jobs),))
        if "SELECT 1 FROM ai_runs" in query:
            return Result((1,) if params[0] in self.runs else None)
        if "INSERT INTO ai_runs" in query:
            self.runs.append(params[0])
        if "INSERT INTO ai_jobs" in query:
            self.jobs.append(params[0])
        if "INSERT INTO ai_idempotency_keys" in query:
            self.keys[tuple(params[:3])] = params[3:5]
        return Result()


def test_dispatch_replay_uses_one_run_and_job(monkeypatch):
    conn = FakeConnection()

    @contextmanager
    def fake_transaction(pool):
        yield conn

    monkeypatch.setattr(runs, "transaction", fake_transaction)
    data = {"runId": "run", "turnId": "turn", "conversationId": "conversation",
            "sourceMessageId": "message", "attempt": 1, "requesterRef": "requester",
            "feature": "chat", "authorizationMode": "PUBLIC_RAG", "authorizationRef": None,
            "deadlineAt": (datetime.now(UTC) + timedelta(seconds=60)).isoformat(),
            "correlationId": "correlation",
            "contextRefs": [], "causationId": "cause", "promptConfigRef": "version"}
    first = runs.dispatch(None, "chat-service", "chat-run:run", data)
    replay = runs.dispatch(None, "chat-service", "chat-run:run", data)
    assert first == (202, replay[1])
    assert replay[0] == 200
    assert conn.runs == ["run"] and conn.jobs == ["run"]
    with pytest.raises(AiError, match="Idempotency") as error:
        runs.dispatch(None, "chat-service", "chat-run:run", data | {"feature": "other"})
    assert error.value.code == "IDEMPOTENCY_CONFLICT"


def test_cancel_cas_terminal_and_replay(monkeypatch):
    conn = FakeConnection()
    state = {"runId": "run", "executionStatus": "QUEUED", "executionVersion": 1,
             "deliveryStatus": "PENDING"}
    original_execute = conn.execute

    def execute(query, params=()):
        if "UPDATE ai_runs SET status = 'CANCELLED'" in query:
            state.update(executionStatus="CANCELLED", executionVersion=2)
        return original_execute(query, params)

    conn.execute = execute

    @contextmanager
    def fake_transaction(pool):
        yield conn

    monkeypatch.setattr(runs, "transaction", fake_transaction)
    monkeypatch.setattr(runs, "_state", lambda connection, run_id: state.copy())
    with pytest.raises(AiError) as error:
        runs.cancel(None, "chat-service", "cancel-a", "run",
                    {"expectedVersion": 2, "reason": "stop"})
    assert error.value.code == "VERSION_CONFLICT"
    body = {"expectedVersion": 1, "reason": "stop"}
    result = runs.cancel(None, "chat-service", "cancel-a", "run", body)
    assert result["executionStatus"] == "CANCELLED"
    assert runs.cancel(None, "chat-service", "cancel-a", "run", body) == result
    assert runs.cancel(None, "chat-service", "cancel-b", "run", body) == result


@pytest.mark.parametrize("status", ["SUCCEEDED", "FAILED", "EXPIRED"])
@pytest.mark.parametrize("expected", [2, 99])
def test_cancel_terminal_does_not_update(monkeypatch, status, expected):
    conn = FakeConnection()
    queries = []
    execute = conn.execute

    def capture(query, params=()):
        queries.append(query)
        return execute(query, params)

    conn.execute = capture

    @contextmanager
    def fake_transaction(pool):
        yield conn

    state = {"runId": "run", "executionStatus": status, "executionVersion": 2,
             "deliveryStatus": "PENDING"}
    monkeypatch.setattr(runs, "transaction", fake_transaction)
    monkeypatch.setattr(runs, "_state", lambda connection, run_id: state.copy())
    assert runs.cancel(None, "chat-service", "key", "run",
                       {"expectedVersion": expected, "reason": "stop"}) == state
    assert not any("UPDATE ai_runs" in q or "UPDATE ai_jobs" in q for q in queries)


def test_queue_full(monkeypatch):
    conn = FakeConnection()
    conn.jobs.append("existing")

    @contextmanager
    def fake_transaction(pool):
        yield conn

    monkeypatch.setattr(runs, "transaction", fake_transaction)
    monkeypatch.setenv("AI_MAX_QUEUE_DEPTH", "1")
    with pytest.raises(AiError) as error:
        runs.dispatch(None, "chat-service", "key", {"runId": "run"})
    assert error.value.code == "AI_QUEUE_FULL"


@pytest.mark.integration
def test_dispatch_and_cancel_postgres(monkeypatch):
    dsn = os.environ.get("AI_DB_TEST_DSN")
    if not dsn:
        pytest.skip("AI_DB_TEST_DSN is not set")
    schema = "ai_dispatch_test_" + uuid4().hex
    with psycopg.connect(dsn, autocommit=True) as admin:
        admin.execute(sql.SQL("CREATE SCHEMA {}").format(sql.Identifier(schema)))
        try:
            admin.execute(sql.SQL("SET search_path TO {}").format(sql.Identifier(schema)))
            migrate(admin, load_migrations(MIGRATIONS_DIR))
            with ConnectionPool(dsn, kwargs={"options": f"-c search_path={schema}"}) as pool:
                monkeypatch.setenv("AI_MAX_QUEUE_DEPTH", "1")
                run_id = str(uuid4())
                data = {"runId": run_id, "turnId": str(uuid4()), "conversationId": str(uuid4()),
                        "sourceMessageId": str(uuid4()), "attempt": 1, "requesterRef": "user",
                        "feature": "chat", "authorizationMode": "PUBLIC_RAG",
                        "authorizationRef": None,
                        "deadlineAt": (datetime.now(UTC) + timedelta(seconds=60)).isoformat(),
                        "correlationId": "correlation", "contextRefs": [],
                        "causationId": "cause", "promptConfigRef": "v1"}
                key = "chat-run:" + run_id
                first = runs.dispatch(pool, "chat-service", key, data)
                assert first == (202, {"runId": run_id, "status": "QUEUED", "version": 1})
                assert runs.dispatch(pool, "chat-service", key, data) == (200, first[1])
                with pytest.raises(AiError) as error:
                    runs.dispatch(pool, "chat-service", "other", data | {"runId": str(uuid4())})
                assert error.value.code == "AI_QUEUE_FULL"
                result = runs.cancel(pool, "chat-service", "cancel", run_id,
                                     {"expectedVersion": 1, "reason": "stop"})
                assert result == {"runId": run_id, "executionStatus": "CANCELLED",
                                  "executionVersion": 2, "deliveryStatus": "PENDING"}
                with pool.connection() as conn:
                    assert conn.execute("SELECT count(*) FROM ai_runs").fetchone()[0] == 1
                    assert conn.execute("SELECT status FROM ai_jobs").fetchone()[0] == "CANCELLED"
                    row = conn.execute("SELECT context_refs, causation_id, prompt_config_ref "
                                       "FROM ai_runs").fetchone()
                    assert row == ([], "cause", "v1")
        finally:
            admin.execute(sql.SQL("DROP SCHEMA {} CASCADE").format(sql.Identifier(schema)))
