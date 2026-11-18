"""Read-only quota pre-check for Chat."""

from datetime import UTC
from typing import Annotated

from fastapi import APIRouter, Depends, Request
from pydantic import BaseModel, ConfigDict, Field

from app.api.internal_runs import LimitedBodyRoute
from app.core.errors import AiError
from app.persistence.db import create_pool
from app.security.service_auth import require_service
from app.usage.quota import peek

router = APIRouter(prefix="/internal/v1/quota-checks", route_class=LimitedBodyRoute)
Service = Annotated[dict, Depends(require_service(["chat-service"]))]


class QuotaRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")
    requesterRef: str = Field(min_length=1)


def check_quota(settings, requester_ref):
    pool = None
    try:
        pool = create_pool(settings)
        pool.open(wait=True, timeout=2)
        with pool.connection(timeout=2) as connection:
            connection.execute("SET LOCAL statement_timeout = '2000ms'")
            return peek(
                connection, requester_ref=requester_ref, daily=settings.ai_quota_daily,
                per_minute=settings.ai_quota_per_minute,
                per_user_concurrency=settings.ai_quota_concurrent_per_user,
                pool_size=settings.ai_worker_concurrency,
            )
    except Exception:
        raise AiError("AI_SERVICE_UNAVAILABLE", 503, "AI service unavailable") from None
    finally:
        if pool is not None:
            pool.close()


@router.post("")
def quota_check(body: QuotaRequest, request: Request, service: Service):
    settings = request.app.state.settings
    if not settings.ai_enabled or not settings.ai_chat_enabled:
        raise AiError("AI_DISABLED", 503, "AI is disabled")
    decision = check_quota(settings, body.requesterRef)
    return {
        "allowed": decision.allowed,
        "code": decision.code,
        "reason": decision.reason,
        "retryAfterSeconds": decision.retry_after,
        "resetAt": (decision.reset_at.astimezone(UTC).isoformat().replace("+00:00", "Z")
                    if decision.reset_at else None),
    }
