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
from app.copilot.worker import serve_copilot
from app.jobs.worker import serve
from app.knowledge.ingestion_worker import serve_ingestion
from app.knowledge.invalidation_delivery import InvalidationDelivery
from app.observability.logging import configure_logging
from app.orchestration.chat_context import ChatContextSource
from app.orchestration.crypto import EncryptionKeyError, ResultCipher
from app.orchestration.delivery import Delivery
from app.orchestration.executor import Executor
from app.orchestration.outbox import terminal_writer
from app.persistence.db import create_pool
from app.prompts.registry import (
    PROMPTS_DIR,
    PostgresPromptRepository,
    PromptRegistry,
    active_from_environment,
)
from app.security.service_token_client import ServiceTokenClient
from app.usage.pricing import BudgetUnavailable, Pricing

log = logging.getLogger(__name__)

EXIT_CONFIG = 2


def load_cipher(settings: Settings) -> ResultCipher:
    return ResultCipher.from_secret(settings.ai_result_encryption_key.reveal())


async def run_worker(executor, writer, delivery, ingestion=None, invalidation=None, copilot=None):
    tasks = [asyncio.create_task(delivery.run())]
    if invalidation is not None:
        tasks.append(asyncio.create_task(invalidation.run()))
    if ingestion is not None:
        tasks.append(asyncio.create_task(ingestion))
    if copilot is not None:
        tasks.append(asyncio.create_task(copilot))
    try:
        await serve(executor, writer)
    finally:
        for task in tasks:
            task.cancel()
        await asyncio.gather(*tasks, return_exceptions=True)


def main() -> int:
    settings = Settings.from_environment()
    configure_logging(settings.log_level, settings.ai_log_redaction_enabled)
    # HTTP client diagnostics can include internal URLs and authentication headers.
    logging.getLogger("httpx").setLevel(logging.WARNING)
    logging.getLogger("httpcore").setLevel(logging.WARNING)
    try:
        cipher = load_cipher(settings)
    except EncryptionKeyError as exc:  # the message names the variable, never its value
        log.error("ai-worker refused to start: %s", exc)
        return EXIT_CONFIG
    for name, value in (("CHAT_INTERNAL_URL", settings.chat_internal_url),
                        ("SERVICE_CLIENT_SECRET_AI_SERVICE",
                         settings.service_client_secret_ai_service.reveal())):
        if not value.strip():
            log.error("ai-worker refused to start: %s is missing", name)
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
        tokens = ServiceTokenClient(settings)
        context = ChatContextSource(settings.chat_internal_url, tokens)
        executor = Executor(pool, settings, registry, pricing, cipher, context)
        delivery = Delivery(pool, cipher, tokens, settings.chat_internal_url)
        invalidation = InvalidationDelivery(pool, tokens, settings.chat_internal_url)
        ingestion = (serve_ingestion(pool, settings, pricing)
                     if settings.ai_knowledge_enabled else None)
        copilot = (serve_copilot(pool, settings, registry, pricing, cipher)
                   if settings.ai_copilot_enabled else None)
        asyncio.run(run_worker(executor, terminal_writer(cipher, settings.ai_result_retention_days),
                               delivery, ingestion, invalidation, copilot))
    finally:
        pool.close()
    return 0


if __name__ == "__main__":
    sys.exit(main())
