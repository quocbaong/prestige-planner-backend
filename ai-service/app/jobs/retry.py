"""Retry policy for transient provider failures (Business §16: at most 2 retries per run)."""

import random
from collections.abc import Callable
from datetime import timedelta


def retry_delay(
    execution_attempt: int,
    retry_after: float | None = None,
    rng: Callable[[], float] = random.random,
) -> timedelta:
    """Exponential backoff with jitter: attempt 1 -> 1-1.5 s, 2 -> 2-3 s, 3 -> 4-6 s ...

    Each delay is strictly longer than the previous one. A provider Retry-After is honoured when
    it is longer.
    """
    seconds = 2 ** (execution_attempt - 1) * (1 + rng() * 0.5)
    if retry_after is not None:
        seconds = max(seconds, retry_after)
    return timedelta(seconds=seconds)


def may_retry(execution_attempt: int, max_retries: int) -> bool:
    """execution_attempt counts claims (1 = first try); N retries means N + 1 tries."""
    return execution_attempt <= max_retries
