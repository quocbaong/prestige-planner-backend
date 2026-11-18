from datetime import UTC, datetime, timedelta
from decimal import Decimal
from pathlib import Path
from uuid import uuid4

import pytest
from app.usage import budget, quota
from app.usage.pricing import BudgetUnavailable, Pricing


class Result:
    def __init__(self, value=None, rowcount=0):
        self.value = value
        self.rowcount = rowcount

    def fetchone(self):
        return self.value


class FakeConnection:
    autocommit = False

    def __init__(self):
        self.reservations = {}
        self.events = {}
        self.runs = {}

    def execute(self, sql, params=()):
        sql = " ".join(sql.split())
        if sql == "SHOW transaction_isolation":
            return Result(("serializable",))
        if "pg_advisory_xact_lock" in sql:
            return Result()
        if "SUM(amount)" in sql:
            org, start, end, now = params
            rows = [
                r
                for r in self.reservations.values()
                if r[3] == start
                and r[4] == end
                and (r[2] in ("settled", "unreported") or (r[2] == "held" and r[5] > now))
            ]
            return Result(
                (
                    sum((r[1] for r in rows), Decimal(0)),
                    sum((r[1] for r in rows if r[6] == org), Decimal(0)),
                )
            )
        if sql.startswith("INSERT INTO ai_budget_reservations"):
            ident, run, _, org, _, start, end, amount, expiry = params
            self.reservations[ident] = [run, amount, "held", start, end, expiry, org]
            return Result()
        if "SELECT run_id, amount, state FROM ai_budget_reservations" in sql:
            row = self.reservations.get(params[0])
            return Result(tuple(row[:3]) if row else None)
        if "SELECT run_id, state FROM ai_usage_events" in sql:
            row = self.events.get(params)
            return Result((row[0], row[1]) if row else None)
        if sql.startswith("INSERT INTO ai_usage_events"):
            (
                ident,
                ref,
                run,
                attempt,
                version,
                inp,
                out,
                reasoning,
                cached,
                estimate,
                settled,
                state,
            ) = params
            key = (ref, attempt)
            old = self.events.get(key)
            if old and (old[1] == "settled" or old[0] != run or old[2] != version):
                return Result()
            self.events[key] = (run, state, version, inp, out, reasoning, cached, estimate, settled)
            return Result((ident,))
        if "SET state='unreported'" in sql:
            self.reservations[params[0]][2] = "unreported"
            return Result()
        if "SET state='expired'" in sql:
            count = 0
            for row in self.reservations.values():
                if row[2] == "held" and row[5] <= params[0]:
                    row[2] = "expired"
                    count += 1
            return Result(rowcount=count)
        if "SET amount=%s, state='settled'" in sql:
            amount, ident = params
            self.reservations[ident][1:3] = [amount, "settled"]
            return Result()
        if "SELECT requester_ref FROM ai_quota_runs" in sql:
            row = self.runs.get(params[0])
            return Result((row[0],) if row else None)
        if "count(*) FILTER" in sql:
            day, minute, _, user = params
            rows = [r for r in self.runs.values() if r[0] == user]
            recent = [r[1] for r in rows if r[1] > minute]
            return Result(
                (
                    sum(r[1] >= day for r in rows),
                    len(recent),
                    sum(r[2] for r in rows),
                    min(recent, default=None),
                )
            )
        if "SELECT count(*) FROM ai_quota_runs" in sql:
            return Result((sum(r[2] for r in self.runs.values()),))
        if sql.startswith("INSERT INTO ai_quota_runs"):
            ident, user, now = params
            self.runs[ident] = [user, now, True]
            return Result()
        if sql.startswith("UPDATE ai_quota_runs"):
            self.runs[params[0]][2] = False
            return Result()
        raise AssertionError(sql)


@pytest.fixture
def pricing():
    return Pricing.load(Path("config/pricing.example.json"))


def test_versions_windows_and_decimal(pricing):
    monday = datetime(2026, 11, 16, 1, tzinfo=UTC)
    peak = pricing.resolve("deepseek", "deepseek-flash", monday)
    off = pricing.resolve("deepseek", "deepseek-flash", monday.replace(hour=4))
    assert peak.input == Decimal("0.30") and off.input == Decimal("0.15")
    assert peak.cost(
        input_tokens=1000000,
        cached_input_tokens=500000,
        output_tokens=100000,
        reasoning_tokens=100000,
    ) == Decimal("0.393")
    assert pricing.resolve("gemini", "gemini-3.8-flash", monday).input == Decimal("0.75")
    assert pricing.resolve("gemini", "gemini-3.8-flash", monday.replace(year=2027)).input == (
        Decimal("1.50")
    )
    with pytest.raises(BudgetUnavailable):
        pricing.resolve("unknown", "unknown", monday)


def test_reserve_settle_and_unreported(pricing):
    db = FakeConnection()
    now = datetime(2026, 11, 16, tzinfo=UTC)
    price = pricing.resolve("deepseek", "deepseek-flash", now)
    args = dict(
        requester_ref="u",
        organization_ref=None,
        feature="chat",
        now=now,
        amount=Decimal("1"),
        expires_at=now + timedelta(hours=1),
        daily_limit=Decimal("2"),
    )
    first = budget.reserve(db, run_id=uuid4(), **args)
    second = budget.reserve(db, run_id=uuid4(), **args)
    with pytest.raises(BudgetUnavailable):
        budget.reserve(db, run_id=uuid4(), **args)
    budget.settle(
        db,
        reservation_id=first,
        provider_request_ref="a",
        execution_attempt=1,
        price=price,
        usage=None,
    )
    assert db.events[("a", 1)][1] == "unreported"
    assert db.reservations[first][2] == "unreported"
    usage = {"input_tokens": 100, "output_tokens": 50, "reasoning_tokens": 5}
    for _ in range(2):
        budget.settle(
            db,
            reservation_id=second,
            provider_request_ref="b",
            execution_attempt=1,
            price=price,
            usage=usage,
        )
    assert len(db.events) == 2
    assert db.events[("b", 1)][8] == price.cost(**usage)


def test_quota_limits():
    now = datetime(2026, 11, 16, tzinfo=UTC)
    db = FakeConnection()
    first, second = uuid4(), uuid4()
    assert quota.admit(
        db,
        daily=30,
        per_minute=5,
        per_user_concurrency=2,
        pool_size=20,
        run_id=first,
        requester_ref="u",
        now=now,
    ).allowed
    assert quota.admit(
        db,
        daily=30,
        per_minute=5,
        per_user_concurrency=2,
        pool_size=20,
        run_id=second,
        requester_ref="u",
        now=now,
    ).allowed
    assert (
        quota.admit(
            db,
            daily=30,
            per_minute=5,
            per_user_concurrency=2,
            pool_size=20,
            run_id=uuid4(),
            requester_ref="u",
            now=now,
        ).reason
        == "USER_ACTIVE_LIMIT"
    )
    quota.finish(db, first)
    quota.finish(db, second)
    for _ in range(3):
        ident = uuid4()
        assert quota.admit(
            db,
            daily=30,
            per_minute=5,
            per_user_concurrency=2,
            pool_size=20,
            run_id=ident,
            requester_ref="u",
            now=now,
        ).allowed
        quota.finish(db, ident)
    assert (
        quota.admit(
            db,
            daily=30,
            per_minute=5,
            per_user_concurrency=2,
            pool_size=20,
            run_id=uuid4(),
            requester_ref="u",
            now=now,
        ).reason
        == "BURST_LIMIT"
    )
    for minute in range(1, 26):
        ident = uuid4()
        assert quota.admit(
            db,
            daily=30,
            per_minute=5,
            per_user_concurrency=2,
            pool_size=20,
            run_id=ident,
            requester_ref="u",
            now=now + timedelta(minutes=minute),
        ).allowed
        quota.finish(db, ident)
    denial = quota.admit(
        db,
        daily=30,
        per_minute=5,
        per_user_concurrency=2,
        pool_size=20,
        run_id=uuid4(),
        requester_ref="u",
        now=now + timedelta(hours=1),
    )
    assert denial.reason == "DAILY_RUN_LIMIT" and denial.retry_after and denial.reset_at
    db = FakeConnection()
    for i in range(20):
        assert quota.admit(
            db,
            daily=30,
            per_minute=5,
            per_user_concurrency=2,
            pool_size=20,
            run_id=uuid4(),
            requester_ref=str(i),
            now=now,
        ).allowed
    assert (
        quota.admit(
            db,
            daily=30,
            per_minute=5,
            per_user_concurrency=2,
            pool_size=20,
            run_id=uuid4(),
            requester_ref="extra",
            now=now,
        ).reason
        == "POOL_ACTIVE_LIMIT"
    )


def test_non_default_quota_limits():
    now = datetime(2026, 11, 16, tzinfo=UTC)
    db = FakeConnection()
    limits = dict(daily=3, per_minute=2, per_user_concurrency=1, pool_size=1)
    first = uuid4()
    assert quota.admit(db, run_id=first, requester_ref="u", now=now, **limits).allowed
    assert (
        quota.admit(db, run_id=uuid4(), requester_ref="u", now=now, **limits).reason
        == "USER_ACTIVE_LIMIT"
    )
    assert (
        quota.admit(db, run_id=uuid4(), requester_ref="v", now=now, **limits).reason
        == "POOL_ACTIVE_LIMIT"
    )
    quota.finish(db, first)
    second = uuid4()
    assert quota.admit(db, run_id=second, requester_ref="u", now=now, **limits).allowed
    quota.finish(db, second)
    assert (
        quota.admit(db, run_id=uuid4(), requester_ref="u", now=now, **limits).reason
        == "BURST_LIMIT"
    )
    third = uuid4()
    assert quota.admit(
        db, run_id=third, requester_ref="u", now=now + timedelta(minutes=1), **limits
    ).allowed
    quota.finish(db, third)
    assert (
        quota.admit(
            db, run_id=uuid4(), requester_ref="u", now=now + timedelta(minutes=2), **limits
        ).reason
        == "DAILY_RUN_LIMIT"
    )


def test_missing_daily_budget_fails_closed():
    now = datetime(2026, 11, 16, tzinfo=UTC)
    with pytest.raises(BudgetUnavailable):
        budget.reserve(FakeConnection(), run_id=uuid4(), requester_ref="u",
                       organization_ref=None, feature="chat", amount=Decimal("1"),
                       expires_at=now + timedelta(hours=1), now=now)


def test_unreported_reservation_counts_after_expiry(pricing):
    db = FakeConnection()
    now = datetime(2026, 11, 16, tzinfo=UTC)
    args = dict(requester_ref="u", organization_ref="org", feature="chat",
                amount=Decimal("1"), expires_at=now + timedelta(minutes=1), now=now,
                daily_limit=Decimal("1"), organization_limit=Decimal("1"))
    ident = budget.reserve(db, run_id=uuid4(), **args)
    budget.settle(db, reservation_id=ident, provider_request_ref="unreported",
                  execution_attempt=1, price=pricing.resolve("deepseek", "deepseek-flash", now),
                  usage=None)
    later = now + timedelta(minutes=2)
    assert budget.release_expired(db, later) == 0
    assert db.reservations[ident][1:3] == [Decimal("1"), "unreported"]
    for limits in ({"daily_limit": Decimal("1"), "organization_limit": Decimal("2")},
                   {"daily_limit": Decimal("2"), "organization_limit": Decimal("1")}):
        with pytest.raises(BudgetUnavailable):
            budget.reserve(db, run_id=uuid4(), **(args | limits | {
                "now": later, "expires_at": later + timedelta(minutes=1)}))
