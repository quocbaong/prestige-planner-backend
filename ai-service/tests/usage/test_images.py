from datetime import UTC, date, datetime, timedelta, timezone
from decimal import Decimal
from uuid import uuid4

import pytest
from app.usage.images import (
    NEURON_CAP,
    charge_banner,
    commit_neurons,
    refund_banner,
    release_neurons,
    reserve_neurons,
    set_exhausted,
)
from app.usage.pricing import BudgetUnavailable

DAY = date(2026, 11, 29)
RESET = datetime(2026, 11, 30, tzinfo=UTC)
# Banner limits reset at midnight in Vietnam; the neuron budget keeps Cloudflare's UTC day.
BANNER_RESET = datetime(2026, 11, 29, 17, tzinfo=UTC)
AMOUNT = Decimal("156.3") * 4


class Result:
    def __init__(self, row=None, *, rowcount=0):
        self.row = row
        self.rowcount = rowcount

    def fetchone(self):
        return self.row


class FakeConnection:
    autocommit = False
    isolation = "serializable"

    def __init__(self):
        self.neurons = {}
        self.banners = {}
        self.locks = 0

    def execute(self, sql, params=()):
        sql = " ".join(sql.split())
        if sql == "SHOW transaction_isolation":
            return Result((self.isolation,))
        if sql.startswith("SELECT pg_advisory_xact_lock"):
            self.locks += 1
            return Result()
        if sql.startswith("INSERT INTO ai_image_neuron_usage (day, reserved)"):
            day, amount, cap = params
            used, reserved = self.neurons.get(day, (0, 0))
            if used + reserved + amount > cap:
                return Result()
            self.neurons[day] = (used, reserved + amount)
            return Result((day,))
        if sql.startswith("UPDATE ai_image_neuron_usage"):
            cap, charge, amount, day, _ = params
            used, reserved = self.neurons.get(day, (0, 0))
            if reserved < amount:
                return Result()
            self.neurons[day] = (min(cap, used + charge), reserved - amount)
            return Result(rowcount=1)
        if sql.startswith("INSERT INTO ai_image_neuron_usage (day, used)"):
            day, cap = params
            self.neurons[day] = (cap, self.neurons.get(day, (0, 0))[1])
            return Result()
        if sql.startswith("SELECT requester_ref FROM ai_banner_quota"):
            row = self.banners.get(params[0])
            return Result(row[:1] if row else None)
        if sql.startswith("SELECT count(*) FROM ai_banner_quota"):
            assert "state = 'CHARGED'" in sql
            return Result((list(self.banners.values()).count((*params, "CHARGED")),))
        if sql.startswith("INSERT INTO ai_banner_quota"):
            generation_id, requester_ref, day = params
            self.banners[generation_id] = (requester_ref, day, "CHARGED")
            return Result()
        if sql.startswith("UPDATE ai_banner_quota"):
            generation_id, = params
            row = self.banners.get(generation_id)
            if row and row[2] == "CHARGED":
                self.banners[generation_id] = (*row[:2], "REFUNDED")
            return Result()
        raise AssertionError(sql)


def test_neuron_admission_and_partial_settlement():
    db = FakeConnection()
    db.neurons[DAY] = (Decimal("9700"), 0)
    rejected = reserve_neurons(db, day=DAY, amount=AMOUNT, cap=9900)
    assert not rejected.allowed
    assert rejected.code == "AI_QUOTA_EXCEEDED"
    assert rejected.reset_at == RESET
    assert rejected.reservation is None
    db.neurons[DAY] = (Decimal("9200"), 0)
    allowed = reserve_neurons(db, day=DAY, amount=AMOUNT)
    assert allowed.allowed
    assert db.neurons[DAY] == (Decimal("9200"), AMOUNT)
    assert not reserve_neurons(db, day=DAY, amount=AMOUNT).allowed
    commit_neurons(db, allowed.reservation, 2)
    assert db.neurons[DAY] == (Decimal("9512.6"), 0)
    assert db.locks == 4


def test_exhaustion_pins_used_during_settlement_and_release():
    db = FakeConnection()
    first = reserve_neurons(db, day=DAY, amount=AMOUNT).reservation
    second = reserve_neurons(db, day=DAY, amount=AMOUNT).reservation
    set_exhausted(db, DAY)
    assert db.neurons[DAY] == (NEURON_CAP, 2 * AMOUNT)
    commit_neurons(db, first, 1)
    release_neurons(db, second)
    assert db.neurons[DAY] == (NEURON_CAP, 0)
    assert not reserve_neurons(db, day=DAY, amount=AMOUNT).allowed
    assert reserve_neurons(db, day=RESET.date(), amount=AMOUNT).allowed


def test_neuron_admission_requires_serializable_transaction():
    db = FakeConnection()
    db.isolation = "read committed"
    with pytest.raises(BudgetUnavailable, match="serializable"):
        reserve_neurons(db, day=DAY, amount=AMOUNT)


def test_banner_limit_replay_refund_and_vietnam_day_rollover():
    db = FakeConnection()
    now = datetime(2026, 11, 29, 23, 59, tzinfo=timezone(timedelta(hours=7)))
    generations = [uuid4() for _ in range(6)]
    for generation_id in generations[:5]:
        assert charge_banner(db, generation_id, "organizer", 5, now=now).allowed
    assert charge_banner(db, generations[0], "organizer", 5, now=now).allowed
    rejected = charge_banner(db, generations[5], "organizer", 5, now=now)
    assert not rejected.allowed
    assert rejected.code == "AI_QUOTA_EXCEEDED"
    assert rejected.reset_at == BANNER_RESET
    assert rejected.retry_after == 60
    assert charge_banner(db, uuid4(), "other-organizer", 5, now=now).allowed
    refund_banner(db, generations[0])
    refund_banner(db, generations[0])
    assert charge_banner(db, generations[0], "organizer", 5, now=now).allowed
    assert charge_banner(db, generations[5], "organizer", 5, now=now).allowed
    assert not charge_banner(db, uuid4(), "organizer", 5, now=now).allowed
    assert charge_banner(db, uuid4(), "organizer", 5, now=BANNER_RESET).allowed
