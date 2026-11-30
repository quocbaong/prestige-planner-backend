"""Banner admission and Cloudflare accounting in caller-owned SERIALIZABLE transactions.

Retry serialization failures around the whole transaction. Keep provider calls outside it.
The neuron table stores daily totals, so settle a hold once in the same transaction
as the caller's fenced generation state change.
"""

from dataclasses import dataclass
from datetime import UTC, date, datetime, time, timedelta
from decimal import Decimal
from math import ceil

from app.usage.budget import _lock
from app.usage.quota import Decision

NEURON_CAP = Decimal("9900")
IMAGES_PER_GENERATION = 4


@dataclass(frozen=True)
class NeuronReservation:
    day: date
    amount: Decimal
    cap: Decimal


@dataclass(frozen=True)
class NeuronDecision(Decision):
    reservation: NeuronReservation | None = None


def _reset_at(day: date) -> datetime:
    return datetime.combine(day + timedelta(days=1), time.min, UTC)


def _neuron_cap(cap: Decimal | int) -> Decimal:
    if type(cap) not in (Decimal, int):
        raise ValueError("neuron cap must be a finite positive number")
    value = Decimal(cap)
    if not value.is_finite() or value <= 0:
        raise ValueError("neuron cap must be a finite positive number")
    return value


def reserve_neurons(
    connection, *, day: date, amount: Decimal, cap: Decimal | int = NEURON_CAP,
) -> NeuronDecision:
    """Hold the full cost of four Cloudflare images for the given UTC day."""
    if type(day) is not date:
        raise ValueError("a UTC date is required")
    if not isinstance(amount, Decimal) or not amount.is_finite() or amount <= 0:
        raise ValueError("neuron amount must be a finite positive Decimal")
    cap = _neuron_cap(cap)
    _lock(connection)
    if amount <= cap:
        held = connection.execute(
            """
            INSERT INTO ai_image_neuron_usage (day, reserved) VALUES (%s, %s)
            ON CONFLICT (day) DO UPDATE
            SET reserved = ai_image_neuron_usage.reserved + EXCLUDED.reserved,
                version = ai_image_neuron_usage.version + 1
            WHERE ai_image_neuron_usage.used + ai_image_neuron_usage.reserved
                + EXCLUDED.reserved <= %s
            RETURNING day
            """,
            (day, amount, cap),
        ).fetchone()
        if held is not None:
            return NeuronDecision(True, reservation=NeuronReservation(day, amount, cap))
    reset = _reset_at(day)
    return NeuronDecision(
        False, "AI_QUOTA_EXCEEDED", "CLOUDFLARE_NEURON_LIMIT",
        max(1, ceil((reset - datetime.now(UTC)).total_seconds())), reset,
    )


def commit_neurons(connection, reservation: NeuronReservation, images_returned: int) -> None:
    """Move the cost of returned images to used and release the rest of the hold."""
    if type(images_returned) is not int or not 0 <= images_returned <= IMAGES_PER_GENERATION:
        raise ValueError("invalid returned image count")
    used = reservation.amount / IMAGES_PER_GENERATION * images_returned
    _lock(connection)
    updated = connection.execute(
        """
        UPDATE ai_image_neuron_usage
        SET used = LEAST(%s, used + %s), reserved = reserved - %s, version = version + 1
        WHERE day = %s AND reserved >= %s
        """,
        (reservation.cap, used, reservation.amount, reservation.day, reservation.amount),
    )
    if updated.rowcount != 1:
        raise ValueError("neuron hold is missing")


def release_neurons(connection, reservation: NeuronReservation) -> None:
    commit_neurons(connection, reservation, 0)


def set_exhausted(connection, day: date, *, cap: Decimal | int = NEURON_CAP) -> None:
    """Pin used at the cap while leaving existing holds available for settlement."""
    if type(day) is not date:
        raise ValueError("a UTC date is required")
    cap = _neuron_cap(cap)
    _lock(connection)
    connection.execute(
        """
        INSERT INTO ai_image_neuron_usage (day, used) VALUES (%s, %s)
        ON CONFLICT (day) DO UPDATE
        SET used = EXCLUDED.used, version = ai_image_neuron_usage.version + 1
        """,
        (day, cap),
    )


def charge_banner(connection, generation_id, requester_ref, limit, *, now=None) -> Decision:
    now = now if now is not None else datetime.now(UTC)
    if now.utcoffset() is None:
        raise ValueError("time must be aware")
    now = now.astimezone(UTC)
    if type(limit) is not int or not 1 <= limit <= 10:
        raise ValueError("banner limit must be an integer between 1 and 10")
    from app.copilot.quota import next_quota_day, quota_day

    day = quota_day(now)
    _lock(connection)
    existing = connection.execute(
        "SELECT requester_ref FROM ai_banner_quota WHERE generation_id = %s",
        (generation_id,),
    ).fetchone()
    if existing is not None:
        if existing[0] != requester_ref:
            raise ValueError("generation belongs to another requester")
        return Decision(True)

    count = connection.execute(
        """
        SELECT count(*) FROM ai_banner_quota
        WHERE requester_ref = %s AND day = %s AND state = 'CHARGED'
        """,
        (requester_ref, day),
    ).fetchone()[0]
    if count >= limit:
        reset = next_quota_day(now)
        return Decision(
            False, "AI_QUOTA_EXCEEDED", "BANNER_DAILY_LIMIT",
            max(1, ceil((reset - now).total_seconds())), reset,
        )
    connection.execute(
        """
        INSERT INTO ai_banner_quota (generation_id, requester_ref, day, state)
        VALUES (%s, %s, %s, 'CHARGED') ON CONFLICT (generation_id) DO NOTHING
        """,
        (generation_id, requester_ref, day),
    )
    return Decision(True)


def refund_banner(connection, generation_id) -> None:
    """Refund an eligible failed generation or a cancellation before any image was saved."""
    _lock(connection)
    connection.execute(
        """
        UPDATE ai_banner_quota SET state = 'REFUNDED'
        WHERE generation_id = %s AND state = 'CHARGED'
        """,
        (generation_id,),
    )
