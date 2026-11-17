"""Local real-provider smoke: `python -m app.orchestration.smoke --question "..."`.

Runs ONLY with APP_ENV=local. Creates one LOCAL_SMOKE run, executes it through the same executor,
queue and outbox as production (with a local-only context source that supplies the question), and
prints status, provider, model, prompt version, token counts and cost. The API key is never
printed. Not reachable from the API.

In Docker (ai-postgres is only on the internal network):
  docker compose --profile ai run --rm -e APP_ENV=local --entrypoint python ai-worker \
      -B -m app.orchestration.smoke --question "Prestige Planner là gì?"
"""

import argparse
import asyncio
import os
import sys
from datetime import UTC, datetime, timedelta
from uuid import uuid4

from app.config import Settings
from app.jobs.queue import LOCAL_SMOKE_FEATURE, TERMINAL, Queue
from app.jobs.worker import Worker
from app.orchestration.crypto import EncryptionKeyError, ResultCipher
from app.orchestration.executor import Executor, Run
from app.orchestration.outbox import terminal_writer
from app.persistence.db import create_pool, transaction
from app.prompts.registry import (
    PROMPTS_DIR,
    PostgresPromptRepository,
    PromptRegistry,
    active_from_environment,
)
from app.usage.pricing import BudgetUnavailable, Pricing

LOCAL_PRICING = "config/pricing.example.json"


class LocalQuestion:
    """Local-only context source: the question typed on the command line."""

    def __init__(self, question: str):
        self.question = question

    def messages(self, run: Run) -> list[dict]:
        return [{"role": "user", "content": self.question}]


def create_run(pool, settings: Settings):
    run_id = uuid4()
    with transaction(pool) as conn:
        conn.execute(
            "INSERT INTO ai_runs (id, turn_id, conversation_id, source_message_id, "
            "source_service, operation_key, attempt, requester_ref, feature, authorization_mode, "
            "status, execution_version, deadline_at, correlation_id, causation_id) "
            "VALUES (%s,%s,%s,%s,'local-smoke',%s,1,'local-smoke',%s,'PUBLIC_RAG',"
            "'QUEUED',1,%s,%s,%s)",
            (run_id, uuid4(), uuid4(), uuid4(), f"smoke:{run_id}", LOCAL_SMOKE_FEATURE,
             datetime.now(UTC) + timedelta(seconds=settings.ai_run_deadline_seconds),
             f"smoke-{run_id}", f"smoke-{run_id}"),
        )
        conn.execute("INSERT INTO ai_jobs (run_id, status) VALUES (%s, 'QUEUED')", (run_id,))
    return run_id


async def execute(pool, settings, executor, on_terminal, run_id) -> None:
    """Drive exactly this run through the production worker path until it is terminal."""
    queue = Queue(pool, f"smoke-{uuid4()}", settings.ai_lease_seconds, on_terminal)
    worker = Worker(queue, executor, heartbeat=settings.ai_heartbeat_seconds,
                    retries=settings.ai_max_transient_retries)
    give_up = datetime.now(UTC) + timedelta(seconds=settings.ai_run_deadline_seconds + 5)
    while datetime.now(UTC) < give_up:
        with transaction(pool) as conn:
            status = conn.execute("SELECT status FROM ai_runs WHERE id = %s",
                                  (run_id,)).fetchone()[0]
        if status in TERMINAL:
            return
        jobs = await asyncio.to_thread(queue.claim, 1, run_id)
        if jobs:
            await worker.execute(jobs[0])
        else:
            await asyncio.sleep(0.5)  # waiting out a retry backoff


def report(pool, cipher: ResultCipher, run_id, show_answer: bool) -> str:
    with transaction(pool) as conn:
        status, error_code, provider, model, prompt = conn.execute(
            "SELECT r.status, r.error_code, r.provider, r.model, p.name || ':' || p.version "
            "FROM ai_runs r LEFT JOIN prompt_versions p ON p.id = r.prompt_version_id "
            "WHERE r.id = %s", (run_id,),
        ).fetchone()
        calls, inp, out, reasoning, cost, unreported = conn.execute(
            "SELECT count(*), COALESCE(sum(input_tokens),0), COALESCE(sum(output_tokens),0), "
            "COALESCE(sum(reasoning_tokens),0), COALESCE(sum(settled_cost),0), "
            "count(*) FILTER (WHERE state = 'unreported') FROM ai_usage_events WHERE run_id = %s",
            (run_id,),
        ).fetchone()
        blob = conn.execute(
            "SELECT encrypted_payload FROM ai_result_outbox WHERE run_id = %s "
            "ORDER BY created_at DESC LIMIT 1", (run_id,),
        ).fetchone()
    print(f"run            {run_id}")
    print(f"status         {status}" + (f" ({error_code})" if error_code else ""))
    print(f"provider       {provider}   model {model}   prompt {prompt}")
    print(f"provider calls {calls}   unreported {unreported}")
    print(f"tokens         input {inp}   output {out}   reasoning {reasoning}")
    print(f"cost (USD)     {cost}")
    if blob is not None:
        payload = cipher.decrypt(run_id, blob[0])  # proves the stored row is encrypted and valid
        print(f"outbox         encrypted; decrypts to status {payload['status']}")
        if show_answer and "answer" in payload:
            print("answer:\n" + payload["answer"])
    return status


def main(argv=None) -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--question", required=True)
    parser.add_argument("--show-answer", action="store_true")
    args = parser.parse_args(argv)
    settings = Settings.from_environment()
    if settings.app_env != "local":
        print("refused: the smoke command runs only with APP_ENV=local", file=sys.stderr)
        return 2
    try:
        cipher = ResultCipher.from_secret(settings.ai_result_encryption_key.reveal())
    except EncryptionKeyError as exc:
        print(f"refused: {exc}", file=sys.stderr)
        return 2
    try:
        pricing = Pricing.load(None if os.environ.get("AI_PRICING_CONFIG") else LOCAL_PRICING)
    except BudgetUnavailable:
        pricing = None  # the run then ends FAILED/AI_BUDGET_UNAVAILABLE, which is reported
    pool = create_pool(settings)
    pool.open(wait=True)
    try:
        registry = PromptRegistry(PostgresPromptRepository(pool), PROMPTS_DIR,
                                  active_from_environment())
        executor = Executor(pool, settings, registry, pricing, cipher,
                            LocalQuestion(args.question))
        run_id = create_run(pool, settings)
        asyncio.run(execute(pool, settings, executor,
                            terminal_writer(cipher, settings.ai_result_retention_days), run_id))
        return 0 if report(pool, cipher, run_id, args.show_answer) == "SUCCEEDED" else 1
    finally:
        pool.close()


if __name__ == "__main__":
    sys.exit(main())
