from contextlib import contextmanager
from copy import deepcopy
from datetime import UTC, datetime, timedelta
from decimal import Decimal
from types import SimpleNamespace
from uuid import uuid4

import pytest
from app.config import Settings
from app.copilot import worker
from app.providers.base import GenerationResult, Usage
from app.providers.errors import OutputInvalidError, ProviderError, TransientProviderError
from app.usage import budget, images
from app.usage.pricing import BudgetUnavailable, Price

NOW = datetime(2026, 11, 30, 0, 0, 1, tzinfo=UTC)
CAP = Decimal(9900)
NEURONS = Decimal("156.3")
PRICE = Price("test-price", Decimal(1), Decimal(1), Decimal(1), Decimal(1), None)


class JobConnection:
    """Model the affected DB rows at the SQL boundary, with commit and rollback."""

    def __init__(self):
        self.job = {
            "id": uuid4(), "requester_ref": "organizer", "fencing_token": 1,
            "provider_call_started_at": None, "status": "RUNNING",
            "created_at": NOW, "expires_at": NOW + timedelta(days=1),
        }
        self.lease_until = NOW + timedelta(seconds=5)
        self.neurons = {}
        self.reservations = {}
        self.usage = []
        self.in_transaction = False
        self.committed_marker = None
        self.statements = []

    @contextmanager
    def transaction(self):
        assert not self.in_transaction
        snapshot = deepcopy(self.__dict__)
        self.in_transaction = True
        try:
            yield self
        except BaseException:
            self.__dict__.update(snapshot)
            raise
        else:
            self.committed_marker = self.job["provider_call_started_at"]
        finally:
            self.in_transaction = False

    def active(self, generation_id, fence):
        return (
            (generation_id, fence) == (self.job["id"], self.job["fencing_token"])
            and self.job["status"] == "RUNNING"
            and NOW < min(self.lease_until, self.job["expires_at"])
        )

    def execute(self, sql, params):
        assert self.in_transaction
        sql = " ".join(sql.split())
        self.statements.append(sql)
        if sql.startswith("SELECT provider_call_started_at"):
            assert "FOR UPDATE" in sql
            assert "fencing_token = %s" in sql and "lease_until > clock_timestamp()" in sql
            row = (self.job["provider_call_started_at"],) if self.active(*params) else None
            return SimpleNamespace(fetchone=lambda: row)
        if sql.startswith("UPDATE generation_artifacts SET provider_call_started_at"):
            assert "provider_call_started_at IS NULL" in sql
            assert "fencing_token = %s" in sql and "lease_until > now()" in sql
            if self.active(*params) and self.job["provider_call_started_at"] is None:
                self.job["provider_call_started_at"] = NOW
                return SimpleNamespace(rowcount=1)
            return SimpleNamespace(rowcount=0)
        if sql.startswith("UPDATE generation_artifacts SET lease_until"):
            assert "fencing_token = %s" in sql and "status = 'RUNNING'" in sql
            assert "lease_until > clock_timestamp()" in sql
            assert "expires_at > clock_timestamp()" in sql
            seconds, generation_id, fence = params
            if self.active(generation_id, fence):
                self.lease_until = NOW + timedelta(seconds=seconds)
                return SimpleNamespace(rowcount=1)
            return SimpleNamespace(rowcount=0)
        if sql.startswith("INSERT INTO ai_image_neuron_usage"):
            return self.write_neurons(sql, params)
        if sql.startswith("SELECT 1 FROM ai_image_neuron_usage"):
            assert "FOR UPDATE" in sql
            day, cap, required = params
            used, reserved = self.neurons[day]
            row = (1,) if used < cap and reserved >= required else None
            return SimpleNamespace(fetchone=lambda: row)
        if sql.startswith("UPDATE ai_image_neuron_usage"):
            assert "used = LEAST(%s, used + %s), reserved = reserved - %s" in sql
            cap, spent, amount, day, minimum = params
            used, reserved = self.neurons[day]
            assert reserved >= minimum == amount
            self.neurons[day] = (min(cap, used + spent), reserved - amount)
            return SimpleNamespace(rowcount=1)
        if sql.startswith("SELECT COALESCE(SUM(amount)"):
            start, end, now = params
            amount = sum(
                row["amount"] for row in self.reservations.values()
                if (row["start"], row["end"]) == (start, end)
                and (row["state"] in {"settled", "unreported"}
                     or (row["state"] == "held" and row["expires"] > now))
            )
            return SimpleNamespace(fetchone=lambda: (amount,))
        if sql.startswith("INSERT INTO ai_budget_reservations"):
            reservation, generation_id, requester_ref, start, end, amount, expires = params
            assert generation_id == self.job["id"] and requester_ref == self.job["requester_ref"]
            self.reservations[reservation] = dict(
                generation_id=generation_id, start=start, end=end, amount=amount,
                expires=expires, state="held",
            )
            return
        if sql.startswith("SELECT amount, state FROM ai_budget_reservations"):
            assert "generation_id = %s FOR UPDATE" in sql
            reservation, generation_id = params
            row = self.reservations[reservation]
            assert generation_id == row["generation_id"]
            return SimpleNamespace(fetchone=lambda: (row["amount"], row["state"]))
        if sql.startswith("INSERT INTO ai_usage_events"):
            self.usage.append(params)
            return
        if sql.startswith("UPDATE ai_budget_reservations SET amount"):
            amount, state, reservation = params
            self.reservations[reservation].update(amount=amount, state=state)
            return
        if sql.startswith("UPDATE ai_budget_reservations SET state='released'"):
            row = self.reservations[params[0]]
            if row["state"] == "held":
                row["state"] = "released"
            return
        raise AssertionError(f"Unexpected SQL: {sql}")

    def write_neurons(self, sql, params):
        day, amount, *limits = params
        used, reserved = self.neurons.get(day, (Decimal(0), Decimal(0)))
        if "(day, used)" in sql:
            assert "SET used = EXCLUDED.used" in sql
            self.neurons[day] = (amount, reserved)
            return
        assert "(day, reserved)" in sql and "RETURNING day" in sql
        cap, = limits
        if used + reserved + amount > cap:
            return SimpleNamespace(fetchone=lambda: None)
        self.neurons[day] = (used, reserved + amount)
        return SimpleNamespace(fetchone=lambda: (day,))


@pytest.fixture
def job_store(monkeypatch):
    class FixedClock(datetime):
        @classmethod
        def now(cls, tz):
            return NOW.astimezone(tz)

    conn = JobConnection()

    def serializable(pool, work):
        with pool.transaction():
            return work(pool)

    def lock(connection):
        assert connection.in_transaction

    monkeypatch.setattr(worker, "datetime", FixedClock)
    monkeypatch.setattr(worker, "transaction", JobConnection.transaction)
    monkeypatch.setattr(worker, "serializable", serializable)
    monkeypatch.setattr(worker, "_lock", lock)
    monkeypatch.setattr(budget, "_lock", lock)
    monkeypatch.setattr(images, "_lock", lock)
    return worker.JobStore(conn, None, Decimal(5), CAP), conn


def begin(store, job, *, amount=Decimal(0), neurons=None, admission_hold=None, hold_repair=False):
    return store.begin(
        job, NOW + timedelta(seconds=90), amount,
        neurons=neurons, admission_hold=admission_hold, hold_repair=hold_repair,
        replace_repair=None,
    )


def test_first_provider_call_observes_committed_marker_and_repair_budget(job_store):
    store, conn = job_store
    run = worker.Execution(store, conn.job.copy(), Settings(), None)

    def provider():
        assert not conn.in_transaction
        assert conn.committed_marker == NOW
        assert [row["state"] for row in conn.reservations.values()] == ["held", "held"]
        return SimpleNamespace(usage=Usage(20, 10, 0))

    run.call_text(PRICE, Decimal(2), provider)
    assert conn.reservations[run.repair_reservation]["amount"] == Decimal(2)
    assert [row["state"] for row in conn.reservations.values()] == ["settled", "held"]
    store.release_repair(run.repair_reservation)
    assert conn.reservations[run.repair_reservation]["state"] == "released"


def test_banner_scene_budgets_dollars_without_touching_quota_neurons_or_image_marker(job_store):
    store, conn = job_store
    conn.job["type"] = "BANNER"
    run = worker.Execution(store, conn.job.copy(), Settings(), None)
    hold = images.NeuronReservation(NOW.date(), NEURONS * 4, CAP)
    run.admission_hold = run.available_hold = hold
    conn.neurons[hold.day] = (Decimal(0), hold.amount)

    def provider():
        assert not conn.in_transaction
        assert len(conn.reservations) == 1
        assert next(iter(conn.reservations.values()))["state"] == "held"
        assert conn.committed_marker is None
        return GenerationResult('{"scene":"A workshop"}', [], "stop", Usage(100, 20, 0))

    run.call_scene_text(PRICE, Decimal(1), provider, deadline=NOW + timedelta(seconds=20))
    row = next(iter(conn.reservations.values()))
    assert row["state"] == "settled" and row["amount"] == PRICE.cost(input_tokens=100, output_tokens=20, reasoning_tokens=0)
    assert len(conn.usage) == 1 and run.text_calls == 0 and run.repair_reservation is None
    assert run.available_hold == hold and conn.neurons[hold.day] == (Decimal(0), hold.amount)
    assert conn.job["provider_call_started_at"] is None
    assert not any("ai_copilot_text_quota" in sql or "ai_image_neuron_usage" in sql for sql in conn.statements)
    # The image call still reuses the untouched admission hold normally.
    _, active = run.begin(Decimal(0), neurons=NEURONS)
    assert active == hold and conn.committed_marker == NOW
    assert conn.neurons[hold.day] == (Decimal(0), hold.amount)


@pytest.mark.parametrize("error", [OutputInvalidError(Usage(100, 20, 0)),
                                   TransientProviderError("AI_TIMEOUT"), RuntimeError("failure")])
def test_scene_failure_settles_usage_once_without_retry_or_repair(job_store, error):
    store, conn = job_store
    run = worker.Execution(store, conn.job.copy(), Settings(), None)
    calls = []

    def provider():
        calls.append(1)
        raise error

    with pytest.raises(type(error)):
        run.call_scene_text(PRICE, Decimal(1), provider, deadline=NOW + timedelta(seconds=20))
    assert calls == [1] and len(conn.reservations) == len(conn.usage) == 1
    expected = "settled" if isinstance(error, OutputInvalidError) else "unreported"
    assert next(iter(conn.reservations.values()))["state"] == expected
    assert conn.committed_marker is None and not conn.neurons


def test_scene_daily_budget_denial_prevents_call_and_preserves_admission(job_store):
    store, conn = job_store
    run = worker.Execution(store, conn.job.copy(), Settings(), None)
    with pytest.raises(BudgetUnavailable):
        run.call_scene_text(PRICE, Decimal(6), lambda: pytest.fail("provider called"),
                            deadline=NOW + timedelta(seconds=20))
    assert not conn.reservations and not conn.usage and conn.committed_marker is None


def test_scene_deadline_after_reserving_releases_unused_dollars(job_store, monkeypatch):
    store, conn = job_store
    run = worker.Execution(store, conn.job.copy(), Settings(), None)
    reserve = store.begin_scene

    def reserve_then_expire(*args):
        reservation = reserve(*args)
        run.deadline = NOW
        return reservation

    monkeypatch.setattr(store, "begin_scene", reserve_then_expire)
    with pytest.raises(ProviderError):
        run.call_scene_text(PRICE, Decimal(1), lambda: pytest.fail("provider called"),
                            deadline=NOW + timedelta(seconds=20))
    assert next(iter(conn.reservations.values()))["state"] == "released"
    assert not conn.usage and conn.committed_marker is None


def test_scene_fence_loss_does_not_call_provider(job_store):
    store, conn = job_store
    run = worker.Execution(store, conn.job.copy(), Settings(), None)
    conn.job["fencing_token"] += 1
    with pytest.raises(worker.LeaseLost):
        run.call_scene_text(PRICE, Decimal(1), lambda: pytest.fail("provider called"),
                            deadline=NOW + timedelta(seconds=20))
    assert not conn.reservations


def test_deadline_crossed_during_commit_prevents_provider_call(job_store, monkeypatch):
    store, conn = job_store
    run = worker.Execution(store, conn.job.copy(), Settings(), None)
    begin_call = store.begin

    def begin_then_expire(*args, **kwargs):
        reservations = begin_call(*args, **kwargs)
        run.deadline = NOW
        return reservations

    monkeypatch.setattr(store, "begin", begin_then_expire)
    with pytest.raises(ProviderError) as exc:
        run.call_text(PRICE, Decimal(2), lambda: pytest.fail("provider called after deadline"))

    assert exc.value.code == "AI_TIMEOUT" and conn.committed_marker == NOW


@pytest.mark.parametrize(
    ("old_day", "started"), [(False, False), (True, False), (True, True)],
)
def test_admission_hold_reuse_and_utc_rollover(job_store, old_day, started):
    store, conn = job_store
    day = NOW.date() - timedelta(days=int(old_day))
    hold = images.NeuronReservation(day, NEURONS * 4, CAP)
    conn.neurons[day] = (Decimal(100), hold.amount)
    if started:
        conn.job["provider_call_started_at"] = NOW - timedelta(seconds=2)

    _, active_hold, _ = begin(store, conn.job.copy(), neurons=NEURONS, admission_hold=hold)

    assert active_hold == images.NeuronReservation(NOW.date(), hold.amount, CAP)
    if old_day:
        assert conn.neurons[day] == (Decimal(100), hold.amount if started else Decimal(0))
        assert conn.neurons[NOW.date()] == (Decimal(0), hold.amount)
    else:
        assert conn.neurons[day] == (Decimal(100), hold.amount)
    assert conn.committed_marker == (NOW - timedelta(seconds=2) if started else NOW)


def test_openai_selected_after_admission_releases_unused_cloudflare_hold(job_store):
    store, conn = job_store
    hold = images.NeuronReservation(NOW.date(), NEURONS * 4, CAP)
    conn.neurons[hold.day] = (Decimal(0), hold.amount)
    _, active_hold, _ = begin(store, conn.job.copy(), admission_hold=hold)
    assert active_hold is None
    assert conn.neurons[hold.day] == (Decimal(0), Decimal(0))


@pytest.mark.parametrize(
    ("limit", "amount", "neurons", "hold_repair"),
    [(None, Decimal(0), NEURONS, False), (Decimal(1), Decimal(2), None, False),
     (Decimal(3), Decimal(2), None, True)],
)
def test_unavailable_budget_rolls_back_without_marking_start(
    job_store, limit, amount, neurons, hold_repair,
):
    store, conn = job_store
    store.daily_limit = limit
    with pytest.raises(BudgetUnavailable):
        begin(store, conn.job.copy(), amount=amount, neurons=neurons, hold_repair=hold_repair)

    assert conn.committed_marker is None and conn.job["provider_call_started_at"] is None
    assert not conn.reservations and not conn.neurons


def test_fencing_blocks_begin_and_heartbeat_from_stale_owner(job_store):
    store, conn = job_store
    stale_job = conn.job.copy()
    conn.job["fencing_token"] += 1
    lease_until = conn.lease_until
    assert not store.heartbeat(stale_job)
    assert conn.lease_until == lease_until
    with pytest.raises(worker.LeaseLost):
        begin(store, stale_job, amount=Decimal(1))
    assert conn.committed_marker is None and not conn.reservations
    assert store.heartbeat(conn.job.copy())
    assert conn.lease_until == NOW + timedelta(seconds=30)
    conn.job["status"] = "CANCELLED"
    assert not store.heartbeat(conn.job.copy())


def test_exhaustion_pins_neuron_cap_and_removes_only_the_batch_hold(job_store):
    store, conn = job_store
    day = NOW.date()
    conn.neurons[day] = (Decimal(100), Decimal(200))
    job = conn.job.copy()
    reservation, hold, _ = begin(store, job, neurons=NEURONS)
    assert conn.neurons[day] == (Decimal(100), Decimal(200) + hold.amount)
    store.settle(job, reservation, PRICE, Decimal(0), {}, exhausted=hold)
    assert conn.neurons[day] == (CAP, Decimal(200))
    assert conn.reservations[reservation]["state"] == "settled"
    assert conn.usage[0][-2:] == (Decimal(0), "settled")


def test_exhaustion_blocks_a_banner_with_an_earlier_admission_hold(job_store):
    store, conn = job_store
    hold = images.NeuronReservation(NOW.date(), NEURONS * 4, CAP)
    conn.neurons[hold.day] = (CAP, hold.amount)

    with pytest.raises(ProviderError) as exc:
        begin(store, conn.job.copy(), neurons=NEURONS, admission_hold=hold)

    assert exc.value.code == "AI_QUOTA_EXCEEDED" and exc.value.retryable
    assert conn.committed_marker is None and not conn.reservations


@pytest.mark.parametrize("cancelled", [False, True])
@pytest.mark.parametrize("cost", [Decimal("0.02"), None])
def test_settlement_records_usage_even_after_cancel(job_store, cancelled, cost):
    store, conn = job_store
    job = conn.job.copy()
    estimate = Decimal(2)
    reservation, _, _ = begin(store, job, amount=estimate)
    if cancelled:
        conn.job["status"] = "CANCELLED"
        conn.reservations[reservation]["state"] = "released"
    tokens = {"input_tokens": 20, "output_tokens": 10, "reasoning_tokens": 2,
              "cached_input_tokens": 3}

    store.settle(job, reservation, PRICE, cost, tokens)
    store.settle(job, reservation, PRICE, cost, tokens)

    state = "unreported" if cost is None else "settled"
    assert len(conn.usage) == 1
    assert conn.usage[0][1:] == (
        str(reservation), job["id"], job["fencing_token"], PRICE.version,
        20, 10, 2, 3, estimate, cost, state,
    )
    assert conn.reservations[reservation]["state"] == state
    assert conn.reservations[reservation]["amount"] == (estimate if cost is None else cost)
    assert conn.job["status"] == ("CANCELLED" if cancelled else "RUNNING")
