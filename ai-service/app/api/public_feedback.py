"""Requester-only feedback endpoint."""

from typing import Annotated, Literal
from uuid import UUID

from fastapi import APIRouter, Depends, Header, Request
from fastapi.responses import JSONResponse
from pydantic import BaseModel, ConfigDict, Field

from app.api.internal_runs import LimitedBodyRoute
from app.observability.logging import correlation_id_context
from app.persistence.db import create_pool
from app.persistence.repositories.feedback import upsert_feedback
from app.security.user_auth import Principal, require_user

router = APIRouter(route_class=LimitedBodyRoute)


class FeedbackBody(BaseModel):
    model_config = ConfigDict(extra="forbid")

    runId: UUID
    rating: Literal["HELPFUL", "NOT_HELPFUL"]
    reasonCode: Literal[
        "INCORRECT", "IRRELEVANT", "MISSING_SOURCE", "UNSAFE", "OTHER"
    ] | None = None
    comment: str | None = Field(default=None, max_length=1000)


@router.post("/api/v1/ai/feedback")
def feedback(
    body: FeedbackBody,
    request: Request,
    principal: Annotated[Principal, Depends(require_user)],
    key: Annotated[str, Header(alias="Idempotency-Key", min_length=1, max_length=64,
                               pattern=r"^[A-Za-z0-9._:-]+$")],
):
    pool = create_pool(request.app.state.settings)
    try:
        pool.open(wait=True)
        status, result = upsert_feedback(
            pool, principal.userId, key, body.model_dump(mode="json"), correlation_id_context.get()
        )
    finally:
        pool.close()
    return JSONResponse(status_code=status, content=result)
