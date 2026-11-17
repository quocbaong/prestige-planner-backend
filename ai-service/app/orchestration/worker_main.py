"""AI worker entry point: `python -m app.orchestration.worker_main` (the ai-worker container).

Fails closed on configuration: a missing or malformed AI_RESULT_ENCRYPTION_KEY stops the process
BEFORE it opens the database or the queue, so nothing is claimed, no provider is called and
nothing is written. Runs stay QUEUED; once the key is fixed and the worker restarts, the sweeper
expires overdue runs with normal encrypted error rows. Readiness already reports the worker as
unavailable while no worker heartbeat exists.
"""

import asyncio
import logging
import sys

from app.config import Settings
from app.jobs.worker import serve
from app.observability.logging import configure_logging
from app.orchestration.crypto import EncryptionKeyError, ResultCipher
from app.orchestration.executor import Executor, NoContextSource
from app.orchestration.outbox import terminal_writer
from app.persistence.db import create_pool
from app.prompts.registry import (
    PROMPTS_DIR,
    PostgresPromptRepository,
    PromptRegistry,
    active_from_environment,
)
from app.usage.pricing import BudgetUnavailable, Pricing

log = logging.getLogger(__name__)

EXIT_CONFIG = 2


def load_cipher(settings: Settings) -> ResultCipher:
    return ResultCipher.from_secret(settings.ai_result_encryption_key.reveal())


def main() -> int:
    settings = Settings.from_environment()
    configure_logging(settings.log_level, settings.ai_log_redaction_enabled)
    try:
        cipher = load_cipher(settings)
    except EncryptionKeyError as exc:  # the message names the variable, never its value
        log.error("ai-worker refused to start: %s", exc)
        return EXIT_CONFIG
    try:
        pricing = Pricing.load()
    except BudgetUnavailable:
        # Not a startup failure: runs end FAILED/AI_BUDGET_UNAVAILABLE before any provider call.
        log.error("pricing configuration unavailable; runs will fail with AI_BUDGET_UNAVAILABLE")
        pricing = None
    pool = create_pool(settings)
    pool.open(wait=True)
    try:
        registry = PromptRegistry(PostgresPromptRepository(pool), PROMPTS_DIR,
                                  active_from_environment())
        executor = Executor(pool, settings, registry, pricing, cipher, NoContextSource())
        asyncio.run(serve(executor, terminal_writer(cipher, settings.ai_result_retention_days)))
    finally:
        pool.close()
    return 0


if __name__ == "__main__":
    sys.exit(main())
