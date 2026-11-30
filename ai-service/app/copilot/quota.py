"""Admission for text generations, independent of chat quota."""

from datetime import UTC, datetime, time, timedelta
from math import ceil

from app.usage.budget import _lock
from app.usage.quota import Decision


def quota_denial(reason: str, reset: datetime, now: datetime) -> Decision:
    return Decision(
        False, "AI_QUOTA_EXCEEDED", reason, max(1, ceil((reset - now).total_seconds())), reset,
    )


def next_utc_day(now: datetime) -> datetime:
    return datetime.combine(now.astimezone(UTC).date() + timedelta(days=1), time.min, UTC)


def charge_text(connection, generation_id, actor, settings, *, now: datetime) -> Decision:
    """Charge once in the SERIALIZABLE transaction that creates the generation."""
    if now.utcoffset() is None:
        raise ValueError("time must be aware")
    now = now.astimezone(UTC)
    _lock(connection)
    count, burst, oldest = connection.execute(
        """
        SELECT count(*) FILTER (WHERE day = %s),
               count(*) FILTER (WHERE created_at > %s),
               min(created_at) FILTER (WHERE created_at > %s)
        FROM ai_copilot_text_quota
        WHERE requester_ref = %s AND day >= %s
        """,
        (now.date(), now - timedelta(minutes=1), now - timedelta(minutes=1),
         actor, (now - timedelta(minutes=1)).date()),
    ).fetchone()
    if count >= settings.ai_quota_daily:
        return quota_denial("COPILOT_DAILY_LIMIT", next_utc_day(now), now)
    if burst >= settings.ai_quota_per_minute:
        return quota_denial("BURST_LIMIT", oldest + timedelta(minutes=1), now)

    active, total = connection.execute(
        """
        SELECT count(*) FILTER (WHERE requester_ref = %s), count(*)
        FROM generation_artifacts
        WHERE type <> 'BANNER' AND status IN ('QUEUED', 'RUNNING') AND expires_at > %s
        """,
        (actor, now),
    ).fetchone()
    if active >= settings.ai_quota_concurrent_per_user:
        return quota_denial("USER_ACTIVE_LIMIT", now + timedelta(seconds=1), now)
    if total >= settings.ai_worker_concurrency:
        return quota_denial("POOL_ACTIVE_LIMIT", now + timedelta(seconds=1), now)

    connection.execute(
        """
        INSERT INTO ai_copilot_text_quota (generation_id, requester_ref, day, created_at)
        VALUES (%s, %s, %s, %s)
        """,
        (generation_id, actor, now.date(), now),
    )
    return Decision(True)
