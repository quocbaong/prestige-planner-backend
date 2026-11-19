"""Durable, idempotent delivery of knowledge invalidations to Chat."""
import asyncio
import logging
import random
from datetime import timedelta

import httpx
from psycopg.rows import dict_row

from app.persistence.db import transaction

log = logging.getLogger(__name__)


class InvalidationDelivery:
    def __init__(self, pool, tokens, base_url, *, transport=None):
        self.pool, self.tokens = pool, tokens
        self.base_url, self.transport = base_url.rstrip("/"), transport

    def claim(self):
        with transaction(self.pool) as conn, conn.cursor(row_factory=dict_row) as cur:
            cur.execute("SELECT * FROM knowledge_invalidation_outbox WHERE status='PENDING' "
                        "AND next_attempt_at<=now() ORDER BY next_attempt_at,event_id "
                        "FOR UPDATE SKIP LOCKED LIMIT 1")
            row = cur.fetchone()
            if row is None:
                return None
            cur.execute("UPDATE knowledge_invalidation_outbox SET attempts=attempts+1, "
                        "next_attempt_at=now()+interval '60 seconds' WHERE event_id=%s "
                        "RETURNING attempts", (row['event_id'],))
            row['attempts'] = cur.fetchone()['attempts']
            return row

    def finish(self, row, status):
        delay = timedelta(seconds=min(3600, 2 ** min(row['attempts'], 11))
                          * random.uniform(0.5, 1))
        with transaction(self.pool) as conn:
            conn.execute("UPDATE knowledge_invalidation_outbox SET status=%s, "
                         "next_attempt_at=now()+%s WHERE event_id=%s AND status='PENDING' "
                         "AND attempts=%s", (status, delay, row['event_id'], row['attempts']))

    async def deliver(self, row):
        status = 'PENDING'
        try:
            token = await self.tokens.get_token('chat-service', 'chat:content-invalidate')
            payload = {"schemaVersion": 1, "eventId": str(row['event_id']),
                       "occurredAt": row['created_at'].isoformat(), "reason": row['reason'],
                       "refs": row['refs']}
            async with httpx.AsyncClient(transport=self.transport, timeout=5) as client:
                response = await client.post(self.base_url + '/internal/v1/content-invalidations',
                    headers={"Authorization": f"Bearer {token}",
                             "Idempotency-Key": str(row['event_id'])}, json=payload)
            if response.status_code == 200:
                status = 'DELIVERED'
            elif response.status_code == 409:
                status = 'FAILED'
                log.error("invalidation conflict event_id=%s", row['event_id'])
        except Exception:
            pass
        await asyncio.to_thread(self.finish, row, status)

    async def run(self):
        while True:
            try:
                row = await asyncio.to_thread(self.claim)
                if row:
                    await self.deliver(row)
                else:
                    await asyncio.sleep(1)
            except asyncio.CancelledError:
                raise
            except Exception:
                log.error("invalidation delivery cycle failed")
                await asyncio.sleep(1)
