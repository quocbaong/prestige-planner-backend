"""Deliver durable outbox events without holding database locks during HTTP calls."""

import asyncio
import logging
import random
from datetime import timedelta
from uuid import UUID

import httpx
from fastapi import HTTPException
from psycopg.rows import dict_row

from app.orchestration.outbox import validate_cards
from app.persistence.db import transaction

log = logging.getLogger(__name__)


class Delivery:
    def __init__(self, pool, cipher, tokens, base_url, *, transport=None):
        self.pool, self.cipher, self.tokens = pool, cipher, tokens
        self.base_url, self.transport = base_url.rstrip("/"), transport

    def claim(self, progress=False):
        table = "ai_progress_outbox" if progress else "ai_result_outbox"
        expiry = "created_at + interval '5 minutes'" if progress else (
            "LEAST(purge_at, created_at + interval '7 days')"
        )
        with transaction(self.pool) as conn, conn.cursor(row_factory=dict_row) as cur:
            cur.execute(
                f"UPDATE {table} SET status = 'FAILED' "
                f"WHERE status = 'PENDING' AND {expiry} <= now()"
            )
            cur.execute(
                f"SELECT * FROM {table} WHERE status = 'PENDING' "
                f"AND next_attempt_at <= now() AND {expiry} > now() "
                "ORDER BY next_attempt_at, event_id FOR UPDATE SKIP LOCKED LIMIT 1"
            )
            row = cur.fetchone()
            if row is None:
                return None
            cur.execute(
                f"UPDATE {table} SET attempts = attempts + 1, "
                "next_attempt_at = now() + interval '60 seconds' WHERE event_id = %s "
                "RETURNING attempts",
                (row["event_id"],),
            )
            row["attempts"] = cur.fetchone()["attempts"]
            return row

    def finish(self, row, progress, status, *, error=None, ack=None):
        table = "ai_progress_outbox" if progress else "ai_result_outbox"
        delay = timedelta(seconds=min(3600, 2 ** min(row["attempts"], 11))
                          * random.uniform(0.5, 1.0))
        with transaction(self.pool) as conn:
            if progress:
                conn.execute(
                    f"UPDATE {table} SET status = %s, next_attempt_at = now() + %s "
                    "WHERE event_id = %s AND status = 'PENDING' AND attempts = %s",
                    (status, delay, row["event_id"], row["attempts"]),
                )
            else:
                ack = ack or {}
                conn.execute(
                    f"UPDATE {table} SET status = %s, next_attempt_at = now() + %s, "
                    "last_error_code = %s, accepted = %s, delivery_status = %s, "
                    "message_id = %s, updated_at = now() "
                    "WHERE event_id = %s AND status = 'PENDING' AND attempts = %s",
                    (status, delay, error, ack.get("accepted"), ack.get("deliveryStatus"),
                     ack.get("messageId"), row["event_id"], row["attempts"]),
                )

    async def deliver(self, row, progress=False):
        try:
            payload = row["payload"] if progress else self.cipher.decrypt(
                row["run_id"], row["encrypted_payload"]
            )
            if not progress and payload.get("status") == "SUCCEEDED":
                validate_cards(payload.get("cards"))
            token = await self.tokens.get_token(audience="chat-service")
            async with httpx.AsyncClient(transport=self.transport, timeout=5) as client:
                response = await client.post(
                    self.base_url + ("/internal/v1/ai-progress" if progress else
                                     "/internal/v1/ai-results"),
                    headers={"Authorization": "Bearer " + token,
                             "Idempotency-Key": str(row["event_id"])}, json=payload,
                )
            if response.status_code == 200:
                data = response.json()
                if not isinstance(data, dict) or not isinstance(data.get("accepted"), bool):
                    raise ValueError("invalid acknowledgement")
                if not progress and (data.get("deliveryStatus") not in
                                     ("COMMITTED", "SUPPRESSED") or
                                     (data.get("messageId") is not None and
                                      not isinstance(data["messageId"], str))):
                    raise ValueError("invalid acknowledgement")
                if not progress and data.get("messageId") is not None:
                    UUID(data["messageId"])
                await asyncio.to_thread(self.finish, row, progress, "DELIVERED", ack=data)
            elif response.status_code == 409:
                await asyncio.to_thread(self.finish, row, progress, "FAILED", error="HTTP_409")
            else:
                await asyncio.to_thread(self.finish, row, progress, "PENDING", error="HTTP_ERROR")
        except (httpx.HTTPError, HTTPException, TimeoutError, ValueError, TypeError):
            await asyncio.to_thread(self.finish, row, progress, "PENDING", error="DELIVERY_ERROR")

    async def run(self):
        while True:
            try:
                found = False
                for progress in (False, True):
                    row = await asyncio.to_thread(self.claim, progress)
                    if row:
                        found = True
                        await self.deliver(row, progress)
                if not found:
                    await asyncio.sleep(1)
            except asyncio.CancelledError:
                raise
            except Exception:
                log.error("outbox delivery cycle failed")
                await asyncio.sleep(1)
