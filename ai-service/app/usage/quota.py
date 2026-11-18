"""Durable, atomic per-user and pool run admission."""

from dataclasses import dataclass
from datetime import UTC, datetime, time, timedelta
from math import ceil

from app.usage.budget import _lock


@dataclass(frozen=True)
class Decision:
    allowed: bool
    code: str | None = None
    reason: str | None = None
    retry_after: int | None = None
    reset_at: datetime | None = None


def admit(
    connection,
    *,
    run_id,
    requester_ref,
    daily,
    per_minute,
    per_user_concurrency,
    pool_size,
    now=None,
):
    now = now or datetime.now(UTC)
    if now.tzinfo is None:
        raise ValueError("time must be aware")
    now = now.astimezone(UTC)
    _lock(connection)
    existing = connection.execute(
        "SELECT requester_ref FROM ai_quota_runs WHERE run_id=%s", (run_id,)
    ).fetchone()
    if existing:
        if existing[0] != requester_ref:
            raise ValueError("run belongs to another requester")
        return Decision(True)
    decision = peek(
        connection, requester_ref=requester_ref, daily=daily, per_minute=per_minute,
        per_user_concurrency=per_user_concurrency, pool_size=pool_size, now=now,
    )
    if decision.allowed:
        connection.execute(
            "INSERT INTO ai_quota_runs (run_id,requester_ref,started_at) VALUES (%s,%s,%s)",
            (run_id, requester_ref, now),
        )
    return decision


def peek(
    connection, *, requester_ref, daily, per_minute, per_user_concurrency, pool_size, now=None
):
    """Evaluate admission limits without reserving a run."""
    now = now or datetime.now(UTC)
    if now.tzinfo is None:
        raise ValueError("time must be aware")
    now = now.astimezone(UTC)
    day = datetime.combine(now.date(), time.min, UTC)
    count, burst, active, oldest = connection.execute(
        """
        SELECT count(*) FILTER (WHERE started_at >= %s),
          count(*) FILTER (WHERE started_at > %s),
          count(*) FILTER (WHERE active),
          min(started_at) FILTER (WHERE started_at > %s)
        FROM ai_quota_runs WHERE requester_ref=%s
    """,
        (day, now - timedelta(minutes=1), now - timedelta(minutes=1), requester_ref),
    ).fetchone()
    pool = connection.execute("SELECT count(*) FROM ai_quota_runs WHERE active").fetchone()[0]
    if count >= daily:
        code, reason, reset = "AI_QUOTA_EXCEEDED", "DAILY_RUN_LIMIT", day + timedelta(days=1)
    elif burst >= per_minute:
        code, reason, reset = "AI_QUOTA_EXCEEDED", "BURST_LIMIT", oldest + timedelta(minutes=1)
    elif active >= per_user_concurrency:
        code, reason, reset = (
            "AI_CONCURRENCY_LIMIT",
            "USER_ACTIVE_LIMIT",
            now + timedelta(seconds=1),
        )
    elif pool >= pool_size:
        code, reason, reset = (
            "AI_CONCURRENCY_LIMIT",
            "POOL_ACTIVE_LIMIT",
            now + timedelta(seconds=1),
        )
    else:
        return Decision(True)
    return Decision(False, code, reason, max(1, ceil((reset - now).total_seconds())), reset)


def finish(connection, run_id):
    _lock(connection)
    connection.execute("UPDATE ai_quota_runs SET active=false WHERE run_id=%s", (run_id,))
