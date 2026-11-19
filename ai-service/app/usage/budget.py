"""Atomic budget operations. Call inside a short, committed database transaction.

All operations require a SERIALIZABLE transaction and the caller must retry the
entire transaction on PostgreSQL serialization failure. Never hold the transaction
during a provider request. Amounts are Decimal USD, not floats.
"""
from datetime import UTC, datetime, time, timedelta
from decimal import Decimal
from uuid import uuid4

from app.usage.pricing import BudgetUnavailable
from app.usage.recorder import record

_LOCK = 47003716001


def _lock(connection):
    if connection.autocommit:
        raise BudgetUnavailable("transaction required")
    if connection.execute("SHOW transaction_isolation").fetchone()[0] != "serializable":
        raise BudgetUnavailable("serializable transaction required")
    connection.execute("SELECT pg_advisory_xact_lock(%s)", (_LOCK,))


def worst_case(price, *, input_tokens, max_output_tokens, max_reasoning_tokens=0,
               repair_input_tokens=0, embedding_tokens=0):
    # The repair is a full additional output/reasoning call.
    return price.cost(input_tokens=input_tokens + repair_input_tokens,
                      output_tokens=max_output_tokens * 2,
                      reasoning_tokens=max_reasoning_tokens * 2,
                      embedding_tokens=embedding_tokens)


def reserve(connection, *, run_id=None, ingestion_job_id=None, requester_ref, organization_ref,
            feature, amount,
            expires_at, daily_limit=None, organization_limit=None, now=None):
    if (run_id is None) == (ingestion_job_id is None):
        raise ValueError("exactly one usage owner is required")
    now = now or datetime.now(UTC)
    if now.tzinfo is None or expires_at.tzinfo is None or expires_at <= now:
        raise ValueError("invalid reservation expiry")
    for value in (amount, daily_limit, organization_limit):
        if value is not None and (
            not isinstance(value, Decimal) or not value.is_finite() or value < 0
        ):
            raise ValueError("amounts must be nonnegative Decimal values")
    if daily_limit is None:
        raise BudgetUnavailable("system budget is not configured")
    if organization_ref is not None and organization_limit is None:
        raise BudgetUnavailable("organization budget is not configured")
    start = datetime.combine(now.astimezone(UTC).date(), time.min, UTC)
    end = start + timedelta(days=1)
    _lock(connection)
    total, org_total = connection.execute("""
        SELECT COALESCE(SUM(amount),0),
               COALESCE(SUM(amount) FILTER (WHERE organization_ref = %s),0)
        FROM ai_budget_reservations
        WHERE period_start = %s AND period_end = %s
          AND (state IN ('settled', 'unreported') OR (state = 'held' AND expires_at > %s))
    """, (organization_ref, start, end, now)).fetchone()
    if ((daily_limit is not None and total + amount > daily_limit) or
            (organization_limit is not None and org_total + amount > organization_limit)):
        raise BudgetUnavailable("budget limit reached")
    reservation_id = uuid4()
    if ingestion_job_id is None:
        connection.execute("""
            INSERT INTO ai_budget_reservations
            (id, run_id, requester_ref, organization_ref, feature, period_start, period_end,
             amount, state, expires_at) VALUES (%s,%s,%s,%s,%s,%s,%s,%s,'held',%s)
        """, (reservation_id, run_id, requester_ref, organization_ref, feature, start, end,
              amount, expires_at))
    else:
        connection.execute("""
            INSERT INTO ai_budget_reservations
            (id, ingestion_job_id, requester_ref, organization_ref, feature, period_start,
             period_end, amount, state, expires_at) VALUES (%s,%s,%s,%s,%s,%s,%s,%s,'held',%s)
        """, (reservation_id, ingestion_job_id, requester_ref, organization_ref, feature,
              start, end, amount, expires_at))
    return reservation_id


def settle(connection, *, reservation_id, provider_request_ref, execution_attempt,
           price, usage, ingestion_job_id=None):
    """Settle disjoint output/reasoning counts; partial reports remain reserved."""
    _lock(connection)
    row = connection.execute(
        "SELECT run_id, amount, state FROM ai_budget_reservations WHERE id=%s FOR UPDATE",
        (reservation_id,),
    ).fetchone()
    if row is None:
        raise BudgetUnavailable("reservation missing")
    run_id, estimate, state = row
    if ingestion_job_id is not None:
        owner = connection.execute("SELECT ingestion_job_id FROM ai_budget_reservations "
                                   "WHERE id=%s",
                                   (reservation_id,)).fetchone()
        if run_id is not None or not owner or owner[0] != ingestion_job_id:
            raise BudgetUnavailable("reservation identity mismatch")
        return _settle_ingestion(connection, reservation_id, ingestion_job_id, estimate, state,
                                 provider_request_ref, execution_attempt, price, usage)
    existing = connection.execute(
        "SELECT run_id, state FROM ai_usage_events "
        "WHERE provider_request_ref=%s AND execution_attempt=%s",
        (provider_request_ref, execution_attempt),
    ).fetchone()
    if existing and existing[1] == "settled":
        if existing[0] != run_id or state != "settled":
            raise BudgetUnavailable("usage identity already settled")
        return
    if state != "held":
        raise BudgetUnavailable("reservation is not held")
    # A partial provider report is not evidence that omitted tokens cost zero.
    required = ({"embedding_tokens"} if usage and "embedding_tokens" in usage else
                {"input_tokens", "output_tokens", "reasoning_tokens"})
    if usage is None or any(usage.get(key) is None for key in required):
        saved = record(connection, provider_request_ref=provider_request_ref, run_id=run_id,
                       execution_attempt=execution_attempt, pricing_version=price.version,
                       estimated_cost=estimate, state="unreported")
        if not saved:
            raise BudgetUnavailable("usage identity conflict")
        connection.execute(
            "UPDATE ai_budget_reservations SET state='unreported', version=version+1, "
            "updated_at=now() WHERE id=%s", (reservation_id,),
        )
        return
    cost = price.cost(**usage)
    if cost > estimate:
        raise BudgetUnavailable("actual cost exceeds reservation")
    recorded_usage = dict(usage)
    recorded_usage["input_tokens"] = (
        recorded_usage.get("input_tokens", 0) + recorded_usage.pop("embedding_tokens", 0)
    )
    saved = record(connection, provider_request_ref=provider_request_ref, run_id=run_id,
                   execution_attempt=execution_attempt, pricing_version=price.version,
                   estimated_cost=estimate, state="settled", settled_cost=cost, **recorded_usage)
    if not saved:
        raise BudgetUnavailable("usage identity conflict")
    connection.execute(
        "UPDATE ai_budget_reservations SET amount=%s, state='settled', "
        "version=version+1, updated_at=now() WHERE id=%s", (cost, reservation_id),
    )


def release(connection, reservation_id):
    _lock(connection)
    connection.execute(
        "UPDATE ai_budget_reservations SET state='released', version=version+1, "
        "updated_at=now() WHERE id=%s AND state='held'", (reservation_id,),
    )


def release_expired(connection, now=None):
    _lock(connection)
    return connection.execute(
        "UPDATE ai_budget_reservations SET state='expired', version=version+1, "
        "updated_at=now() WHERE state='held' AND expires_at <= %s", (now or datetime.now(UTC),),
    ).rowcount


def _settle_ingestion(connection, reservation_id, job_id, estimate, state, request_ref,
                      attempt, price, usage):
    if state != "held":
        raise BudgetUnavailable("reservation is not held")
    reported = usage is not None and usage.get("embedding_tokens") is not None
    cost = price.cost(**usage) if reported else None
    if cost is not None and cost > estimate:
        raise BudgetUnavailable("actual cost exceeds reservation")
    status = "settled" if reported else "unreported"
    connection.execute(
        "INSERT INTO ai_usage_events (id,provider_request_ref,run_id,ingestion_job_id,"
        "execution_attempt,pricing_version,input_tokens,output_tokens,reasoning_tokens,"
        "cached_input_tokens,estimated_cost,settled_cost,state) "
        "VALUES (%s,%s,NULL,%s,%s,%s,%s,0,0,0,%s,%s,%s)",
        (uuid4(), request_ref, job_id, attempt, price.version,
         usage["embedding_tokens"] if reported else 0, estimate, cost, status),
    )
    connection.execute(
        "UPDATE ai_budget_reservations SET amount=%s,state=%s,version=version+1,"
        "updated_at=now() WHERE id=%s", (cost if reported else estimate, status, reservation_id)
    )
