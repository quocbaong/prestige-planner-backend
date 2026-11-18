"""In-memory queue with the same lease/fencing semantics as app.jobs.queue.Queue (fake clock)."""

import threading
from dataclasses import dataclass, field
from datetime import UTC, datetime, timedelta
from uuid import UUID, uuid4

import pytest
from app.jobs.queue import (
    CANCELLED,
    EXPIRED,
    LOCAL_SMOKE_FEATURE,
    TERMINAL,
    Job,
    check_transition,
)


class FakeClock:
    def __init__(self):
        self.now = datetime(2026, 11, 16, 12, 0, tzinfo=UTC)

    def __call__(self) -> datetime:
        return self.now

    def advance(self, seconds: float) -> None:
        self.now += timedelta(seconds=seconds)


@dataclass
class Row:
    run_status: str
    deadline_at: datetime
    correlation_id: str
    cancel_requested_at: datetime | None = None
    error_code: str | None = None
    retryable: bool | None = None
    status: str = "QUEUED"
    lease_owner: str | None = None
    lease_until: datetime | None = None
    fencing_token: int = 0
    execution_attempt: int = 0
    provider_retries: int = 0
    next_attempt_at: datetime | None = None
    feature: str = "CHAT"
    results: list = field(default_factory=list)


class Store:
    def __init__(self, clock: FakeClock, lease_seconds: int = 30):
        self.clock, self.lease_seconds = clock, lease_seconds
        self.rows: dict[UUID, Row] = {}
        self.lock = threading.Lock()
        self.claims: list[tuple[str, UUID]] = []
        self.capacity_rows: dict[str, tuple[int, int]] = {}

    def add(self, deadline_in: float = 90, correlation_id: str = "corr-1") -> UUID:
        run_id = uuid4()
        now = self.clock()
        self.rows[run_id] = Row(
            "QUEUED", now + timedelta(seconds=deadline_in), correlation_id, next_attempt_at=now
        )
        return run_id

    def cancel(self, run_id: UUID) -> None:
        self.rows[run_id].cancel_requested_at = self.clock()

    def queue(self, owner: str, on_terminal=None) -> "MemoryQueue":
        return MemoryQueue(self, owner, on_terminal)


class MemoryQueue:
    """Same public API and guarantees as app.jobs.queue.Queue."""

    def __init__(self, store: Store, owner: str, on_terminal=None):
        self.store, self.owner, self.on_terminal = store, owner, on_terminal

    def _owned(self, row: Row, job: Job, now: datetime) -> bool:
        return (
            row.status == "RUNNING"
            and row.lease_owner == self.owner
            and row.fencing_token == job.fencing_token
            and row.lease_until > now
        )

    def claim(self, count: int, run_id=None) -> list[Job]:
        s, now, jobs, only = self.store, self.store.clock(), [], run_id
        with s.lock:
            for run_id, row in s.rows.items():
                if len(jobs) >= count:
                    break
                if (run_id != only) if only is not None else row.feature == LOCAL_SMOKE_FEATURE:
                    continue  # same rule as Queue.claim: smoke runs only by name
                runnable = (
                    row.run_status in ("QUEUED", "RUNNING")
                    and row.next_attempt_at <= now
                    and (
                        row.status == "QUEUED"
                        or (row.status == "RUNNING" and row.lease_until <= now)
                    )
                )
                if not runnable:
                    continue
                if row.run_status == "QUEUED":
                    check_transition("QUEUED", "RUNNING")
                row.run_status = row.status = "RUNNING"
                row.lease_owner, row.lease_until = (
                    self.owner,
                    now + timedelta(seconds=s.lease_seconds),
                )
                row.fencing_token += 1
                row.execution_attempt += 1
                s.claims.append((self.owner, run_id))
                jobs.append(
                    Job(
                        run_id,
                        row.fencing_token,
                        row.execution_attempt,
                        row.deadline_at,
                        row.correlation_id,
                        row.provider_retries,
                    )
                )
        return jobs

    def heartbeat(self, job: Job) -> bool:
        s, now = self.store, self.store.clock()
        with s.lock:
            row = s.rows[job.run_id]
            if not self._owned(row, job, now):
                return False
            row.lease_until = now + timedelta(seconds=s.lease_seconds)
            return True

    def state(self, job: Job) -> str:
        s, now = self.store, self.store.clock()
        with s.lock:
            row = s.rows.get(job.run_id)
            if not row or not self._owned(row, job, now):
                return "STALE"
            if row.cancel_requested_at is not None:
                return "CANCELLED"
            return "EXPIRED" if row.deadline_at <= now else "RUNNING"

    def complete(self, job: Job, write=None):
        return self._terminate(job, "SUCCEEDED", None, None, write)

    def finish(self, job: Job, status: str, error_code=None, retryable=None) -> bool:
        if status not in TERMINAL:
            raise ValueError("Invalid terminal status")
        return self._terminate(job, status, error_code, retryable, None) is not None

    def _terminate(self, job, status, error_code, retryable, write):
        s, now = self.store, self.store.clock()
        with s.lock:
            row = s.rows[job.run_id]
            if not self._owned(row, job, now) or row.run_status != "RUNNING":
                return None
            if row.cancel_requested_at is not None:
                status, error_code, retryable = CANCELLED
            elif row.deadline_at <= now:
                status, error_code, retryable = EXPIRED
            elif write is not None:
                write(row.results)
            check_transition(row.run_status, status)
            row.run_status = row.status = status
            row.error_code, row.retryable = error_code, retryable
            row.lease_owner = row.lease_until = None
            if status != "SUCCEEDED" and self.on_terminal is not None:
                self.on_terminal(row.results, job.run_id, status, error_code, retryable)
            return status

    def reschedule(self, job: Job, delay: timedelta, *, provider_retry: bool = True) -> bool:
        s, now = self.store, self.store.clock()
        with s.lock:
            row = s.rows[job.run_id]
            if (
                not self._owned(row, job, now)
                or row.run_status != "RUNNING"
                or row.cancel_requested_at is not None
                or row.deadline_at <= now + delay
            ):
                return False
            row.status, row.lease_owner, row.lease_until = "QUEUED", None, None
            row.provider_retries += int(provider_retry)
            row.next_attempt_at = now + delay
            return True

    def release(self, job: Job) -> bool:
        s = self.store
        with s.lock:
            row = s.rows[job.run_id]
            if (
                row.status != "RUNNING"
                or row.lease_owner != self.owner
                or row.fencing_token != job.fencing_token
            ):
                return False
            row.status, row.lease_owner, row.lease_until = "QUEUED", None, None
            row.fencing_token += 1
            return True

    def capacity(self, capacity: int, in_flight: int) -> None:
        self.store.capacity_rows[self.owner] = (capacity, in_flight)


def pytest_configure(config):
    config.addinivalue_line("markers", "integration: requires AI_DB_TEST_DSN")


@pytest.fixture
def clock() -> FakeClock:
    return FakeClock()


@pytest.fixture
def store(clock) -> Store:
    return Store(clock)
