"""Chat service-only run dispatch and reconciliation."""

from datetime import UTC, datetime, timedelta
from typing import Annotated
from uuid import UUID

from fastapi import APIRouter, Depends, Header, Request
from fastapi.responses import JSONResponse
from fastapi.routing import APIRoute

from app.api.schemas_internal import AckRequest, CancelRequest, Dispatch
from app.core.errors import AiError
from app.persistence.db import create_pool
from app.persistence.repositories import runs
from app.security.service_auth import require_service


class LimitedBodyRoute(APIRoute):
    def get_route_handler(self):
        handler = super().get_route_handler()

        async def limited(request: Request):
            if request.method == "POST":
                body = bytearray()
                async for chunk in request.stream():
                    body.extend(chunk)
                    if len(body) > 1024 * 1024:
                        raise AiError("AI_INPUT_INVALID", 422, "Invalid input")
                request._body = bytes(body)
            return await handler(request)

        return limited


router = APIRouter(prefix="/internal/v1/runs", route_class=LimitedBodyRoute)
Service = Annotated[dict, Depends(require_service(["chat-service"]))]
Key = Annotated[str, Header(alias="Idempotency-Key", min_length=1, max_length=64,
                            pattern=r"^[A-Za-z0-9._:-]+$")]


def repository_call(request, function, *args):
    pool = create_pool(request.app.state.settings)
    try:
        pool.open(wait=True)
        return function(pool, *args)
    finally:
        pool.close()


@router.post("")
def create_run(body: Dispatch, request: Request, service: Service, key: Key):
    if key != f"chat-run:{body.runId}":
        raise AiError("AI_INPUT_INVALID", 422, "Invalid idempotency key")
    settings = request.app.state.settings
    if not settings.ai_enabled or not settings.ai_chat_enabled:
        raise AiError("AI_DISABLED", 503, "AI is disabled")
    if body.authorizationMode == "DELEGATED" and not settings.ai_personal_tools_enabled:
        raise AiError("AI_FEATURE_FORBIDDEN", 403, "Forbidden")
    if body.authorizationMode == "DELEGATED" and body.feature != "AI_CHAT":
        raise AiError("AI_FEATURE_FORBIDDEN", 403, "Forbidden")
    deadline_limit = datetime.now(UTC) + timedelta(seconds=settings.ai_run_deadline_seconds + 5)
    if body.deadlineAt > deadline_limit:
        raise AiError("AI_INPUT_INVALID", 422, "Invalid input",
                      [{"field": "deadlineAt", "reason": "Deadline exceeds run limit"}])
    status, result = repository_call(
        request, runs.dispatch, service["sub"], key, body.model_dump(mode="json"), settings
    )
    return JSONResponse(status_code=status, content=result)


@router.get("/{run_id}")
def get_run(run_id: UUID, request: Request, service: Service):
    return repository_call(request, runs.get_run, run_id)


@router.post("/{run_id}/cancel")
def cancel_run(run_id: UUID, body: CancelRequest, request: Request, service: Service, key: Key):
    return repository_call(request, runs.cancel, service["sub"], key, run_id,
                           body.model_dump(mode="json"))


@router.post("/{run_id}/ack")
def ack_run(run_id: UUID, body: AckRequest, request: Request, service: Service, key: Key):
    return repository_call(request, runs.ack, service["sub"], key, run_id,
                           body.model_dump(mode="json"), request.app.state.settings)
