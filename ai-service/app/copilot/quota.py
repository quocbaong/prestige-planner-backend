"""Admission for text generations, independent of chat quota."""

from datetime import UTC, date, datetime, time, timedelta
from math import ceil
from zoneinfo import ZoneInfo

from app.usage.budget import _lock
from app.usage.quota import Decision


def quota_denial(reason: str, reset: datetime, now: datetime) -> Decision:
    return Decision(
        False, "AI_QUOTA_EXCEEDED", reason, max(1, ceil((reset - now).total_seconds())), reset,
    )


# Organizer daily limits follow the Vietnamese calendar day. The Cloudflare neuron budget keeps
# UTC days because Cloudflare resets its free allocation at 00:00 UTC.
QUOTA_TIMEZONE = ZoneInfo("Asia/Ho_Chi_Minh")


def quota_day(now: datetime) -> date:
    return now.astimezone(QUOTA_TIMEZONE).date()


def next_quota_day(now: datetime) -> datetime:
    midnight = datetime.combine(quota_day(now) + timedelta(days=1), time.min, QUOTA_TIMEZONE)
    return midnight.astimezone(UTC)


# Preserve the burst counter and actual provider spend. Invalid schedules do not
# consume an organizer daily slot, including when the worker commits a failure late.
DAILY_BILLABLE = """
    NOT EXISTS (
        SELECT 1 FROM generation_artifacts g
        WHERE g.id = ai_copilot_text_quota.generation_id
          AND g.type = 'SCHEDULE' AND g.status = 'FAILED'
          AND g.error_code = 'AI_OUTPUT_INVALID'
    )
"""


def charge_text(connection, generation_id, actor, settings, *, now: datetime) -> Decision:
    """Charge once in the SERIALIZABLE transaction that creates the generation."""
    if now.utcoffset() is None:
        raise ValueError("time must be aware")
    now = now.astimezone(UTC)
    _lock(connection)
    count, burst, oldest = connection.execute(
        f"""
        SELECT count(*) FILTER (WHERE day = %s AND {DAILY_BILLABLE}),
               count(*) FILTER (WHERE created_at > %s),
               min(created_at) FILTER (WHERE created_at > %s)
        FROM ai_copilot_text_quota
        WHERE requester_ref = %s AND day >= %s
        """,
        (quota_day(now), now - timedelta(minutes=1), now - timedelta(minutes=1),
         actor, quota_day(now - timedelta(minutes=1))),
    ).fetchone()
    if count >= settings.ai_quota_daily:
        return quota_denial("COPILOT_DAILY_LIMIT", next_quota_day(now), now)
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
        (generation_id, actor, quota_day(now), now),
    )
    return Decision(True)
