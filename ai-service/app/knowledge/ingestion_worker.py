"""Run ingestion without blocking the asyncio delivery and run workers."""

import asyncio
import logging
from uuid import uuid4

from app.knowledge.ingestion import Ingestion

log = logging.getLogger(__name__)


async def serve_ingestion(pool, settings, pricing):
    worker = Ingestion(pool, settings, pricing, str(uuid4()))
    while True:
        try:
            job = await asyncio.to_thread(worker.claim)
            if job is None:
                await asyncio.sleep(1)
                continue
            running = asyncio.create_task(asyncio.to_thread(worker.process, job))
            try:
                while not running.done():
                    done, _ = await asyncio.wait(
                        {running}, timeout=max(1, settings.ai_lease_seconds / 3)
                    )
                    if not done and not await asyncio.to_thread(worker.heartbeat, job):
                        break
                await running
            finally:
                if not running.done():
                    running.cancel()
        except asyncio.CancelledError:
            raise
        except Exception:
            # Exception strings and stack traces can contain source text.
            log.error("knowledge ingestion worker failed")
            await asyncio.sleep(1)
