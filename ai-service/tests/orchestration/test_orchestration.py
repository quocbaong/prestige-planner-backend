"""Run executor, encrypted outbox, worker entry and smoke guard.

Unit tests run everywhere; the executor scenarios run the real queue, quota, budget and outbox on
PostgreSQL (AI_DB_TEST_DSN) with a fake provider, one throwaway schema per test.
"""

import asyncio
import base64
import logging
import os
import threading
import time
from decimal import Decimal
from pathlib import Path
from uuid import uuid4

import psycopg
import pytest
from app.config import Secret, Settings
from app.jobs.queue import Queue
from app.orchestration import smoke, worker_main
from app.orchestration.crypto import EncryptionKeyError, ResultCipher
from app.orchestration.executor import Executor, usage_for_settlement
from app.orchestration.outbox import terminal_writer
from app.persistence.migrate import MIGRATIONS_DIR, load_migrations, migrate
from app.persistence.repositories import runs
from app.prompts.registry import PostgresPromptRepository, PromptRegistry
from app.providers.base import GenerationResult, Usage
from app.providers.errors import OutputInvalidError, TransientProviderError
from app.usage.pricing import Pricing
from psycopg import sql
from psycopg_pool import ConnectionPool

PRICING = Path(__file__).resolve().parents[2] / "config" / "pricing.example.json"
ANSWER = "Prestige Planner is an event platform."
RESULT_FIELDS = {
    "schemaVersion",
    "eventId",
    "runId",
    "turnId",
    "attempt",
    "correlationId",
    "sourceMessageId",
    "status",
    "completedAt",
    "version",
    "causationId",
}


# --- unit -------------------------------------------------------------------------------------


def test_cipher_round_trip_binds_run_and_hides_plaintext():
    cipher = ResultCipher(os.urandom(32))
    run_id, other = uuid4(), uuid4()
    blob = cipher.encrypt(run_id, {"answer": ANSWER})
    assert ANSWER.encode() not in blob
    assert cipher.decrypt(run_id, blob) == {"answer": ANSWER}
    with pytest.raises(ValueError):
        cipher.decrypt(other, blob)  # a row copied onto another run does not decrypt
    assert cipher.encrypt(run_id, {"a": 1}) != cipher.encrypt(run_id, {"a": 1})  # fresh nonce


@pytest.mark.parametrize("value", ["", "   ", "not base64!!", base64.b64encode(b"x" * 16).decode()])
def test_cipher_rejects_missing_or_malformed_key(value):
    with pytest.raises(EncryptionKeyError):
        ResultCipher.from_secret(value)


def test_settlement_removes_reasoning_overlap_and_keeps_partial_unreported():
    assert usage_for_settlement(Usage(10, 12, 2, "r")) == {
        "input_tokens": 10,
        "output_tokens": 10,
        "reasoning_tokens": 2,
    }
    assert usage_for_settlement(Usage(10, 12, None, "r")) is None
    assert usage_for_settlement(Usage(None, 12, 2, "r")) is None
    assert usage_for_settlement(Usage(10, 1, 2, "r")) is None
    assert usage_for_settlement(None) is None


@pytest.mark.parametrize("value", [None, "", "short", base64.b64encode(b"k" * 31).decode()])
def test_worker_main_refuses_bad_key_before_any_database_work(monkeypatch, caplog, value):
    if value is None:
        monkeypatch.delenv("AI_RESULT_ENCRYPTION_KEY", raising=False)
    else:
        monkeypatch.setenv("AI_RESULT_ENCRYPTION_KEY", value)

    def forbidden(*_args, **_kwargs):
        raise AssertionError("must not open the database or the queue")

    monkeypatch.setattr(worker_main, "create_pool", forbidden)
    monkeypatch.setattr(worker_main, "serve", forbidden)
    monkeypatch.setattr(worker_main, "configure_logging", lambda *_: None)
    with caplog.at_level(logging.ERROR):
        assert worker_main.main() != 0
    assert "AI_RESULT_ENCRYPTION_KEY" in caplog.text
    if value:
        assert value.strip() not in caplog.text


@pytest.mark.parametrize("missing", ["CHAT_INTERNAL_URL", "SERVICE_CLIENT_SECRET_AI_SERVICE"])
def test_worker_requires_chat_context_configuration_before_pool(monkeypatch, caplog, missing):
    monkeypatch.setenv("AI_RESULT_ENCRYPTION_KEY", base64.b64encode(b"k" * 32).decode())
    monkeypatch.setenv("CHAT_INTERNAL_URL", "http://chat")
    monkeypatch.setenv("SERVICE_CLIENT_SECRET_AI_SERVICE", "secret-value")
    monkeypatch.setenv(missing, "")
    monkeypatch.setattr(worker_main, "configure_logging", lambda *_: None)
    monkeypatch.setattr(worker_main, "create_pool", lambda *_: pytest.fail("opened the database"))
    with caplog.at_level(logging.ERROR):
        assert worker_main.main() == worker_main.EXIT_CONFIG
    assert missing in caplog.text
    assert "secret-value" not in caplog.text


def test_worker_builds_chat_context_source(monkeypatch):
    from types import SimpleNamespace

    monkeypatch.setenv("AI_RESULT_ENCRYPTION_KEY", base64.b64encode(b"k" * 32).decode())
    monkeypatch.setenv("CHAT_INTERNAL_URL", "http://chat")
    monkeypatch.setenv("SERVICE_CLIENT_SECRET_AI_SERVICE", "secret-value")
    monkeypatch.setattr(worker_main, "configure_logging", lambda *_: None)
    monkeypatch.setattr(worker_main, "create_pool", lambda *_: SimpleNamespace(
        open=lambda **_: None, close=lambda: None
    ))
    monkeypatch.setattr(worker_main, "PromptRegistry", lambda *_: None)
    monkeypatch.setattr(worker_main, "Executor", lambda *args: args[5])
    monkeypatch.setattr(worker_main, "Delivery", lambda *_: None)

    async def run(executor, *_args):
        assert isinstance(executor, worker_main.ChatContextSource)

    monkeypatch.setattr(worker_main, "run_worker", run)
    assert worker_main.main() == 0


def test_smoke_refuses_outside_local(monkeypatch, capsys):
    monkeypatch.setenv("APP_ENV", "production")
    monkeypatch.setattr(smoke, "create_pool", lambda *_: pytest.fail("opened the database"))
    assert smoke.main(["--question", "hi"]) != 0
    assert "APP_ENV=local" in capsys.readouterr().err


# --- PostgreSQL scenarios ---------------------------------------------------------------------


@pytest.fixture
def pool():
    dsn = os.environ.get("AI_DB_TEST_DSN")
    if not dsn:
        pytest.skip("AI_DB_TEST_DSN is not set")
    schema = "ai_orch_test_" + uuid4().hex
    with psycopg.connect(dsn, autocommit=True) as admin:
        admin.execute(sql.SQL("CREATE SCHEMA {}").format(sql.Identifier(schema)))
        try:
            admin.execute(sql.SQL("SET search_path TO {}").format(sql.Identifier(schema)))
            migrate(admin, load_migrations(MIGRATIONS_DIR))
            created = ConnectionPool(
                dsn,
                min_size=1,
                max_size=8,
                open=False,
                kwargs={"options": f"-c search_path={schema}"},
            )
            created.open(wait=True)
            try:
                yield created
            finally:
                created.close()
        finally:
            admin.execute(sql.SQL("DROP SCHEMA {} CASCADE").format(sql.Identifier(schema)))


@pytest.fixture
def prompts(tmp_path):
    (tmp_path / "system").mkdir()
    (tmp_path / "system" / "v1.md").write_text("SYSTEM PROMPT V1", encoding="utf-8")
    (tmp_path / "system" / "v2.md").write_text("SYSTEM PROMPT V2", encoding="utf-8")
    return tmp_path


class FakeProvider:
    """Plays a script: each step is a GenerationResult, an exception, or a callable."""

    def __init__(self, *steps):
        self.steps, self.calls, self.system_prompts = list(steps), 0, []

    def generate(self, messages, tools, output_schema, deadline, budget, model_config):
        self.calls += 1
        self.system_prompts.append(messages[0]["content"])
        step = self.steps[min(self.calls, len(self.steps)) - 1]
        if callable(step) and not isinstance(step, GenerationResult):
            step = step()
        if isinstance(step, Exception):
            raise step
        return step


def ok(n=1):
    return GenerationResult(ANSWER, [], "stop", Usage(10, 12, 2, f"req-{n}"))


class Setup:
    def __init__(
        self,
        pool,
        prompts,
        provider,
        *,
        deadline=90,
        pricing=True,
        daily_limit=Decimal("5"),
        active="v1",
    ):
        self.pool, self.provider = pool, provider
        self.settings = Settings(
            ai_provider="deepseek",
            deepseek_api_key=Secret("k"),
            ai_run_deadline_seconds=deadline,
            ai_daily_cost_limit=daily_limit,
        )
        self.cipher = ResultCipher(os.urandom(32))
        self.prompts = prompts
        self.executor = Executor(
            pool,
            self.settings,
            self.registry(active),
            Pricing.load(str(PRICING)) if pricing else None,
            self.cipher,
            smoke.LocalQuestion("What is Prestige Planner?"),
            provider_for=lambda _: provider,
        )

    def registry(self, active):
        return PromptRegistry(PostgresPromptRepository(self.pool), self.prompts, {"system": active})

    def run(self):
        run_id = smoke.create_run(self.pool, self.settings)
        asyncio.run(
            smoke.execute(
                self.pool, self.settings, self.executor, terminal_writer(self.cipher, 7), run_id
            )
        )
        return run_id

    def query(self, statement, *args):
        with self.pool.connection() as conn:
            return conn.execute(statement, args).fetchall()

    def run_row(self, run_id):
        return self.query(
            "SELECT status, error_code, retryable, prompt_version_id, provider, "
            "model, pricing_version, execution_version FROM ai_runs WHERE id = %s",
            run_id,
        )[0]

    def usage(self, run_id):
        return self.query(
            "SELECT state, input_tokens, output_tokens, reasoning_tokens "
            "FROM ai_usage_events WHERE run_id = %s ORDER BY created_at",
            run_id,
        )

    def outbox(self, run_id):
        """Every row must be ciphertext that decrypts to a schema-shaped Result."""
        rows = self.query(
            "SELECT encrypted_payload, status, purge_at > now() FROM "
            "ai_result_outbox WHERE run_id = %s",
            run_id,
        )
        payloads = []
        for blob, status, future_purge in rows:
            blob = bytes(blob)
            assert status == "PENDING" and future_purge
            assert ANSWER.encode() not in blob and b'"status"' not in blob
            payload = self.cipher.decrypt(run_id, blob)
            assert RESULT_FIELDS <= payload.keys()
            payloads.append(payload)
        return payloads


def assert_error_result(setup, run_id, status, code, retryable):
    row = setup.run_row(run_id)
    assert row[:3] == (status, code, retryable)
    [payload] = setup.outbox(run_id)
    assert payload["status"] == status and payload["errorCode"] == code
    assert payload["retryable"] is retryable and "answer" not in payload
    assert payload["version"] == row[7]


@pytest.mark.integration
def test_success_pins_settles_and_writes_encrypted_answer(pool, prompts):
    setup = Setup(pool, prompts, FakeProvider(ok()))
    run_id = setup.run()
    status, code, _, prompt_id, provider, model, pricing, version = setup.run_row(run_id)
    assert (status, code) == ("SUCCEEDED", None)
    assert prompt_id and provider == "deepseek" and model == "deepseek-flash" and pricing
    assert setup.usage(run_id) == [("settled", 10, 10, 2)]  # output excludes the 2 reasoning
    [payload] = setup.outbox(run_id)
    assert payload["status"] == "SUCCEEDED" and payload["answer"] == ANSWER
    assert payload["outcome"] == "ANSWERED" and "errorCode" not in payload
    assert payload["citations"] == payload["cards"] == payload["contentAccessRefs"] == []
    assert payload["version"] == version == 3  # dispatch 1, QUEUED->RUNNING 2, terminal 3
    assert setup.query("SELECT active FROM ai_quota_runs WHERE run_id = %s", run_id) == [(False,)]
    assert setup.query("SELECT state FROM ai_budget_reservations WHERE run_id = %s", run_id) == [
        ("settled",)
    ]


@pytest.mark.integration
@pytest.mark.parametrize("kwargs", [{"pricing": False}, {"daily_limit": Decimal("0")}])
def test_budget_unavailable_fails_before_any_provider_call(pool, prompts, kwargs):
    provider = FakeProvider(ok())
    setup = Setup(pool, prompts, provider, **kwargs)
    run_id = setup.run()
    assert provider.calls == 0
    assert_error_result(setup, run_id, "FAILED", "AI_BUDGET_UNAVAILABLE", False)


@pytest.mark.integration
def test_timeout_on_every_attempt_fails_after_two_retries(pool, prompts):
    provider = FakeProvider(TransientProviderError("AI_TIMEOUT"))
    setup = Setup(pool, prompts, provider)
    run_id = setup.run()
    assert provider.calls == 3
    assert_error_result(setup, run_id, "FAILED", "AI_TIMEOUT", True)
    # A timed-out call may still have been billed: recorded as unreported, never as zero.
    assert [row[0] for row in setup.usage(run_id)] == ["unreported"] * 3
    # Its reservation moves to 'unreported' (not 'held'), so release_expired never frees it and
    # the estimate keeps counting against the daily cap.
    assert {
        row[0]
        for row in setup.query("SELECT state FROM ai_budget_reservations WHERE run_id = %s", run_id)
    } == {"unreported"}


@pytest.mark.integration
def test_deadline_reached_first_expires(pool, prompts):
    def slow_timeout():
        time.sleep(2.5)
        return TransientProviderError("AI_TIMEOUT")

    provider = FakeProvider(slow_timeout)
    setup = Setup(pool, prompts, provider, deadline=2)
    run_id = setup.run()
    assert provider.calls == 1
    assert_error_result(setup, run_id, "EXPIRED", "AI_TIMEOUT", True)


@pytest.mark.integration
def test_invalid_output_twice_fails_without_answer(pool, prompts):
    provider = FakeProvider(
        OutputInvalidError(Usage(10, 12, 2, "bad-1")), OutputInvalidError(Usage(11, 13, 3, "bad-2"))
    )
    setup = Setup(pool, prompts, provider)
    run_id = setup.run()
    assert provider.calls == 2  # the original call and exactly one repair
    assert_error_result(setup, run_id, "FAILED", "AI_OUTPUT_INVALID", False)
    assert setup.usage(run_id) == [("settled", 10, 10, 2), ("settled", 11, 10, 3)]


@pytest.mark.integration
def test_repair_success_after_one_invalid_output(pool, prompts):
    provider = FakeProvider(OutputInvalidError(Usage(10, 12, 2, "bad-1")), ok(2))
    setup = Setup(pool, prompts, provider)
    run_id = setup.run()
    assert setup.run_row(run_id)[0] == "SUCCEEDED" and provider.calls == 2
    assert len(setup.usage(run_id)) == 2


@pytest.mark.integration
def test_cancel_mid_run_discards_late_answer_but_records_tokens(pool, prompts, monkeypatch):
    holder = {}

    def cancel_then_answer():
        run_id = holder["run_id"]
        version = runs.get_run(pool, run_id)["executionVersion"]
        runs.cancel(
            pool,
            "chat-service",
            "cancel-1",
            run_id,
            {"expectedVersion": version, "reason": "USER_CANCELLED"},
        )
        return ok()

    provider = FakeProvider(cancel_then_answer)
    setup = Setup(pool, prompts, provider)
    original = smoke.create_run

    def remember(*args):
        holder["run_id"] = original(*args)
        return holder["run_id"]

    monkeypatch.setattr(smoke, "create_run", remember)
    run_id = setup.run()
    assert provider.calls == 1
    assert_error_result(setup, run_id, "CANCELLED", "AI_CANCELLED", False)
    assert setup.usage(run_id) == [("settled", 10, 10, 2)]


@pytest.mark.integration
def test_prompt_pinned_at_first_execution_survives_active_change(pool, prompts):
    switched = threading.Event()
    setup = Setup(pool, prompts, None)

    def fail_then_switch():
        setup.executor.registry = setup.registry("v2")  # AI_PROMPT_ACTIVE changes mid-run
        switched.set()
        return TransientProviderError("AI_PROVIDER_UNAVAILABLE")

    provider = FakeProvider(fail_then_switch, ok())
    setup.executor.provider_for = lambda _: provider
    first = setup.run()
    assert switched.is_set() and setup.run_row(first)[0] == "SUCCEEDED"
    assert provider.system_prompts == ["SYSTEM PROMPT V1", "SYSTEM PROMPT V1"]

    later = FakeProvider(ok(3))
    setup.executor.provider_for = lambda _: later
    second = setup.run()
    assert later.system_prompts == ["SYSTEM PROMPT V2"]
    versions = dict(
        setup.query(
            "SELECT r.id, p.version FROM ai_runs r "
            "JOIN prompt_versions p ON p.id = r.prompt_version_id"
        )
    )
    assert versions == {first: "v1", second: "v2"}


@pytest.mark.integration
def test_regular_worker_cannot_steal_a_smoke_run_on_retry(pool, prompts):
    """The bug seen live: the production ai-worker claimed a smoke run's retry and failed it."""
    provider = FakeProvider(TransientProviderError("AI_PROVIDER_UNAVAILABLE"), ok())
    setup = Setup(pool, prompts, provider, deadline=15)
    intruder, stolen, done = Queue(pool, "regular-worker"), [], threading.Event()

    def compete():
        while not done.is_set():
            stolen.extend(intruder.claim(5))
            time.sleep(0.02)

    thread = threading.Thread(target=compete)
    thread.start()
    try:
        run_id = setup.run()
    finally:
        done.set()
        thread.join()
    assert stolen == []
    assert setup.run_row(run_id)[0] == "SUCCEEDED" and provider.calls == 2


def test_executor_awaits_context_and_passes_only_messages():
    from datetime import UTC, datetime, timedelta
    from types import SimpleNamespace

    from app.orchestration.executor import Run

    item = Run(uuid4(), "requester", None, "AI_CHAT", datetime.now(UTC) + timedelta(seconds=30),
               uuid4(), "deepseek", "configured-model", "price", uuid4())
    seen = []

    class Context:
        async def messages(self, run):
            assert run is item
            return [{"role": "user", "content": "question"}]

    class Registry:
        def lookup(self, version):
            return "system prompt"

    class Ctx:
        job = SimpleNamespace(run_id=item.id)

        async def checkpoint(self):
            pass

        async def complete(self, writer):
            seen.append("completed")

    executor = Executor(None, Settings(), Registry(), None, None, Context(),
                        provider_for=lambda _: object())
    executor._load = lambda _: item
    executor._admit = lambda _: None
    executor._pin = lambda run: run

    async def call(job, run, provider, messages, call_no):
        seen.append(messages)
        return ok()

    executor._call = call
    asyncio.run(executor(Ctx()))
    assert seen == [[{"role": "system", "content": "system prompt"},
                     {"role": "user", "content": "question"}], "completed"]


def test_chat_prompt_preserves_vietnamese_text():
    from pathlib import Path

    from app.prompts.registry import load_prompts

    prompt_dir = Path(__file__).resolve().parents[2] / "app" / "prompts"
    text = load_prompts(prompt_dir)[("chat", "v1")].text
    assert "?" not in text
    assert "ạ" in text and "ư" in text
