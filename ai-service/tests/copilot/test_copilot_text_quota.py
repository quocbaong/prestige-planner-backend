from datetime import UTC, datetime, timedelta, timezone
from types import SimpleNamespace
from uuid import uuid4

import pytest
from app.config import Settings
from app.copilot.quota import charge_text


class Connection:
    autocommit = False

    def __init__(self):
        self.slots = []
        self.active = (0, 0)

    def execute(self, query, params=()):
        assert "ai_quota_runs" not in query and "ai_runs" not in query
        if query == "SHOW transaction_isolation":
            row = ("serializable",)
        elif "pg_advisory_xact_lock" in query:
            row = (None,)
        elif "SELECT count(*) FILTER (WHERE day" in query:
            day, cutoff, _, actor, first_day = params
            timestamps = [created for _, owner, used_day, created in self.slots
                          if owner == actor and used_day >= first_day and created > cutoff]
            count = sum(owner == actor and used_day == day
                        for _, owner, used_day, _ in self.slots)
            row = (count, len(timestamps), min(timestamps, default=None))
        elif "FROM generation_artifacts" in query:
            assert "type <> 'BANNER'" in query
            row = self.active
        else:
            assert "INSERT INTO ai_copilot_text_quota" in query
            self.slots.append(params)
            row = None
        return SimpleNamespace(fetchone=lambda: row)


def test_thirty_text_slots_per_requester_and_vietnam_day():
    conn = Connection()
    settings = Settings()
    start = datetime(2026, 11, 29, 16, tzinfo=UTC)  # 23:00 in Vietnam
    for minute in range(30):
        now = start + timedelta(minutes=minute)
        assert charge_text(conn, uuid4(), "alice", settings, now=now).allowed

    denied = charge_text(conn, uuid4(), "alice", settings, now=now)
    assert denied.code == "AI_QUOTA_EXCEEDED" and denied.reason == "COPILOT_DAILY_LIMIT"
    assert denied.reset_at == datetime(2026, 11, 29, 17, tzinfo=UTC)  # midnight in Vietnam
    assert denied.retry_after == 31 * 60 and len(conn.slots) == 30
    assert charge_text(conn, uuid4(), "bob", settings, now=now).allowed
    local = denied.reset_at.astimezone(timezone(timedelta(hours=7)))
    assert charge_text(conn, uuid4(), "alice", settings, now=local).allowed
    assert conn.slots[-1][2] == local.date()


@pytest.mark.parametrize("active,reason", [
    ((2, 2), "USER_ACTIVE_LIMIT"), ((0, 20), "POOL_ACTIVE_LIMIT"),
])
def test_checks_text_only_concurrency(active, reason):
    conn = Connection()
    conn.active = active
    now = datetime(2026, 11, 29, 12, tzinfo=UTC)
    denied = charge_text(conn, uuid4(), "alice", Settings(), now=now)
    assert denied.reason == reason and denied.retry_after == 1
    assert not conn.slots


def test_burst_spans_utc_midnight():
    conn = Connection()
    now = datetime(2026, 11, 29, 23, 59, 59, tzinfo=UTC)
    settings = Settings(ai_quota_per_minute=1)
    assert charge_text(conn, uuid4(), "alice", settings, now=now).allowed
    denied = charge_text(conn, uuid4(), "alice", settings, now=now + timedelta(seconds=1))
    assert denied.reason == "BURST_LIMIT" and denied.reset_at == now + timedelta(minutes=1)
    assert denied.retry_after == 59 and len(conn.slots) == 1
