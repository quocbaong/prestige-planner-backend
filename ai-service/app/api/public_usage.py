"""Caller usage and administrator-only aggregates."""
import base64
import binascii
import json
from datetime import UTC, datetime, timedelta
from typing import Annotated, Literal

from fastapi import APIRouter, Depends, Query, Request

from app.core.errors import AiError
from app.persistence.db import create_pool
from app.persistence.repositories.usage import aggregates, my_usage
from app.security.user_auth import Principal, require_user

router = APIRouter(prefix="/api/v1/ai")


def invalid(field):
    return AiError("AI_INPUT_INVALID", 422, "Invalid input",
                   [{"field": field, "reason": "Invalid value"}])


def checked_query(request, allowed):
    if set(request.query_params) - allowed:
        raise invalid("query")


@router.get("/usage/me")
def usage_me(request: Request, principal: Annotated[Principal, Depends(require_user)],
             period: Literal["DAY", "MONTH"] = "DAY"):
    checked_query(request, {"period"})
    now = datetime.now(UTC)
    start = now.replace(hour=0, minute=0, second=0, microsecond=0)
    if period == "MONTH":
        start = start.replace(day=1)
        end = (start.replace(day=28) + timedelta(days=4)).replace(day=1)
    else:
        end = start + timedelta(days=1)
    with create_pool(request.app.state.settings) as pool, pool.connection() as connection:
        values, count = my_usage(connection, principal.userId, start, end)
        daily_start = now.replace(hour=0, minute=0, second=0, microsecond=0)
        daily_count = count if period == "DAY" else my_usage(
            connection, principal.userId, daily_start, daily_start + timedelta(days=1)
        )[1]
    estimated, settled, unreported, inputs, outputs = values
    # The configured quota is daily, including when viewing the monthly ledger.
    remaining = max(0, request.app.state.settings.ai_quota_daily - daily_count)
    return {"periodStart": start.isoformat(), "periodEnd": end.isoformat(),
            "resetAt": end.isoformat(), "currency": "USD", "estimatedCost": str(estimated),
            "settledCost": str(settled), "unreportedCalls": unreported, "requestCount": count,
            "inputTokens": inputs, "outputTokens": outputs, "remainingRuns": remaining}


@router.get("/admin/usage")
def admin_usage(request: Request, principal: Annotated[Principal, Depends(require_user)],
                start: Annotated[datetime, Query(alias="from")],
                end: Annotated[datetime, Query(alias="to")], feature: str | None = None,
                provider: str | None = None, cursor: str | None = None):
    if principal.role != "ADMIN":
        raise AiError("AI_FORBIDDEN", 403, "Forbidden")
    checked_query(request, {"from", "to", "feature", "provider", "cursor"})
    if (start.tzinfo is None or end.tzinfo is None or end <= start
            or end - start > timedelta(days=31)):
        raise invalid("from")
    scope = [start.astimezone(UTC).isoformat(), end.astimezone(UTC).isoformat(), feature, provider]
    offset = 0
    if cursor:
        try:
            data = json.loads(base64.urlsafe_b64decode(cursor.encode()).decode())
            if data["scope"] != scope or type(data["offset"]) is not int or data["offset"] < 0:
                raise ValueError
            offset = data["offset"]
        except (ValueError, KeyError, TypeError, binascii.Error, UnicodeError):
            raise invalid("cursor") from None
    with create_pool(request.app.state.settings) as pool, pool.connection() as connection:
        rows = aggregates(connection, start, end, feature, provider, offset)
    items = [{"feature": f, "provider": p, "currency": "USD", "estimatedCost": str(est),
              "settledCost": str(settled), "unreportedCalls": unreported, "requestCount": count,
              "inputTokens": inputs, "outputTokens": outputs}
             for f, p, est, settled, unreported, count, inputs, outputs in rows[:50]]
    more = len(rows) > 50
    next_cursor = base64.urlsafe_b64encode(json.dumps(
        {"scope": scope, "offset": offset + 50}, separators=(",", ":")
    ).encode()).decode() if more else None
    return {"items": items, "hasMore": more, "nextCursor": next_cursor}
