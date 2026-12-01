"""Purge expired Copilot payloads and release expired generation budget holds."""

import asyncio
import logging

from app.copilot.repository import GenerationRepository
from app.persistence.db import serializable
from app.usage.budget import _lock

log = logging.getLogger(__name__)
PURGE_BATCH_SIZE = 100
PURGE_INTERVAL_SECONDS = 60


def purge(pool, cipher):
    def purge_batch(conn):
        # Use the same lock order as admission/cancel before locking generation rows.
        _lock(conn)
        return GenerationRepository(conn, cipher).purge_expired(limit=PURGE_BATCH_SIZE)

    while True:
        count = serializable(pool, purge_batch)
        if count < PURGE_BATCH_SIZE:
            break

    def release_expired(conn):
        _lock(conn)
        conn.execute(
            """
            UPDATE ai_budget_reservations
            SET state = 'expired', version = version + 1, updated_at = now()
            WHERE generation_id IS NOT NULL AND state = 'held' AND expires_at <= now()
            """
        )

    serializable(pool, release_expired)


async def run_purge(pool, cipher):
    while True:
        try:
            await asyncio.to_thread(purge, pool, cipher)
        except Exception:
            log.error("Copilot generation purge failed")
        await asyncio.sleep(PURGE_INTERVAL_SECONDS)
