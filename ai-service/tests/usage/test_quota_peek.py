from datetime import UTC, datetime, timedelta

import pytest
from app.usage.quota import peek

NOW = datetime(2026, 11, 17, 12, 0, tzinfo=UTC)


class Connection:
    def __init__(self, row, pool):
        self.rows = iter([row, (pool,)])
        self.queries = []

    def execute(self, query, params=None):
        assert query.strip().upper().startswith("SELECT")
        self.queries.append((query, params))
        return self

    def fetchone(self):
        return next(self.rows)


@pytest.mark.parametrize(("row", "pool", "code", "reason", "reset"), [
    ((0, 0, 0, None), 0, None, None, None),
    ((30, 5, 2, NOW), 20, "AI_QUOTA_EXCEEDED", "DAILY_RUN_LIMIT",
     datetime(2026, 11, 18, tzinfo=UTC)),
    ((2, 5, 2, NOW - timedelta(seconds=30)), 20, "AI_QUOTA_EXCEEDED", "BURST_LIMIT",
     NOW + timedelta(seconds=30)),
    ((2, 2, 2, NOW), 20, "AI_CONCURRENCY_LIMIT", "USER_ACTIVE_LIMIT",
     NOW + timedelta(seconds=1)),
    ((2, 2, 1, NOW), 20, "AI_CONCURRENCY_LIMIT", "POOL_ACTIVE_LIMIT",
     NOW + timedelta(seconds=1)),
])
def test_peek(row, pool, code, reason, reset):
    connection = Connection(row, pool)
    result = peek(connection, requester_ref="user", daily=30, per_minute=5,
                  per_user_concurrency=2, pool_size=20, now=NOW)
    assert (result.allowed, result.code, result.reason, result.reset_at) == (
        code is None, code, reason, reset)
    assert result.retry_after == (int((reset - NOW).total_seconds()) if reset else None)
    assert len(connection.queries) == 2


def test_peek_rejects_naive_time():
    with pytest.raises(ValueError):
        peek(Connection(None, 0), requester_ref="user", daily=30, per_minute=5,
             per_user_concurrency=2, pool_size=20, now=NOW.replace(tzinfo=None))
