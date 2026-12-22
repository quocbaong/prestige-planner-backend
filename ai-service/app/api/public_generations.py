"""Requester-only Organizer generation and draft image endpoints."""

import json
from typing import Annotated
from uuid import UUID

from fastapi import APIRouter, Depends, Request, Response
from fastapi.concurrency import run_in_threadpool
from fastapi.responses import JSONResponse

from app.api.internal_runs import Key, LimitedBodyRoute
from app.api.schemas_copilot import GENERATION_PATH, GenerationVersion, generation_response
from app.copilot.banner_composer import MAX_BYTES
from app.copilot.schemas import EventDraftRequest, GenerationRequest
from app.copilot.service import GenerationService, QuotaExceeded, missing
from app.copilot.validation import preview_brief
from app.core.errors import AiError, error_response
from app.integrations.event_access import EventAccessClient
from app.security.service_token_client import ServiceTokenClient
from app.security.user_auth import Principal, require_user

router = APIRouter(prefix=GENERATION_PATH, route_class=LimitedBodyRoute)
_PRIVATE = {"Cache-Control": "private, no-store"}


def organizer(principal: Annotated[Principal, Depends(require_user)]) -> Principal:
    if principal.role != "ORGANIZER":
        raise AiError("AI_FEATURE_FORBIDDEN", 403, "Organizer role required")
    return principal


def enabled(request: Request):
    settings = request.app.state.settings
    if not settings.ai_enabled or not settings.ai_copilot_enabled:
        raise AiError("AI_DISABLED", 503, "Copilot is disabled")


def service(request: Request):
    return GenerationService(request.app.state.settings)


def event_client(request: Request):
    settings = request.app.state.settings
    return EventAccessClient(settings, ServiceTokenClient(settings))


Organizer = Annotated[Principal, Depends(organizer)]
Service = Annotated[GenerationService, Depends(service)]
Events = Annotated[EventAccessClient, Depends(event_client)]


async def authorize_event(events, actor, event_id):
    if event_id is not None and not await events.copilot_owner(event_id, actor):
        missing()


async def authorize_generation(domain, events, actor, generation_id):
    row = await run_in_threadpool(domain.metadata, actor, generation_id)
    await authorize_event(events, actor, row["event_id"])


def projection(row, result=None, status=200):
    headers = dict(_PRIVATE)
    if status == 202:
        headers["Location"] = f"{GENERATION_PATH}/{row['id']}"
    return JSONResponse(generation_response(row, result), status_code=status, headers=headers)


async def command_response(domain, actor, command, *args, status):
    try:
        value, replay = await run_in_threadpool(command, actor, *args)
    except QuotaExceeded as exc:
        response = error_response(exc)
        response.headers["Retry-After"] = str(exc.retry_after)
        return response
    if replay:
        return projection(*await run_in_threadpool(domain.detail, actor, value))
    return projection(value, status=status)


def normalized(body: GenerationRequest) -> dict:
    try:
        payload = json.loads(body.model_dump_json(exclude_none=True))
    except ValueError:
        raise AiError("AI_INPUT_INVALID", 422, "Invalid Unicode text") from None
    if body.eventId is not None:
        try:
            payload["eventId"] = str(UUID(body.eventId))
        except ValueError:
            missing()
    if body.formRevision is not None and body.formRevision > 2**63 - 1:
        raise AiError("AI_INPUT_INVALID", 422, "Invalid input", [
            {"field": "body.formRevision", "reason": "Out of range"},
        ])
    return payload


@router.put("/backgrounds")
async def upload_background(request: Request, principal: Organizer, domain: Service):
    enabled(request)
    data = bytearray()
    async for chunk in request.stream():
        data.extend(chunk)
        if len(data) > MAX_BYTES:
            raise AiError("AI_INPUT_INVALID", 413, "Background exceeds 10 MB")
    result = await run_in_threadpool(domain.upload_background, principal.userId, bytes(data))
    return JSONResponse(result, headers=dict(_PRIVATE), status_code=201)


@router.get("/backgrounds/{background_id}")
async def background(background_id: UUID, principal: Organizer, domain: Service):
    data = await run_in_threadpool(domain.background, principal.userId, background_id)
    return Response(content=data, media_type="image/jpeg", headers=_PRIVATE)


@router.post("/preview")
async def preview(body: EventDraftRequest, principal: Organizer, request: Request):
    """Parse the brief locally before admission. No model, stored artifact or quota charge."""
    enabled(request)
    normalized(body)
    facts = await run_in_threadpool(preview_brief, body)
    return JSONResponse(facts, headers=dict(_PRIVATE))


@router.post("")
async def create(body: GenerationRequest, principal: Organizer, domain: Service,
                 events: Events, key: Key, request: Request):
    enabled(request)
    actor = principal.userId
    payload = normalized(body)
    await authorize_event(events, actor, payload.get("eventId"))
    return await command_response(domain, actor, domain.create, key, payload, status=202)


# Declared before "/{generation_id}" so "quota" is never parsed as a generation id.
@router.get("/quota")
async def quota(principal: Organizer, domain: Service, request: Request):
    enabled(request)
    body = await run_in_threadpool(domain.quota, principal.userId)
    return JSONResponse(body, headers=dict(_PRIVATE))


@router.get("/{generation_id}")
async def get(generation_id: UUID, principal: Organizer, domain: Service, events: Events):
    actor = principal.userId
    await authorize_generation(domain, events, actor, generation_id)
    return projection(*await run_in_threadpool(domain.detail, actor, generation_id))


@router.post("/{generation_id}/cancel")
async def cancel(generation_id: UUID, body: GenerationVersion, principal: Organizer,
                 domain: Service, events: Events, key: Key):
    actor = principal.userId
    await authorize_generation(domain, events, actor, generation_id)
    return await command_response(
        domain, actor, domain.cancel, key, generation_id, body.expectedVersion, status=200,
    )


@router.post("/{generation_id}/retry")
async def retry(generation_id: UUID, body: GenerationVersion, principal: Organizer,
                domain: Service, events: Events, key: Key, request: Request):
    enabled(request)
    actor = principal.userId
    await authorize_generation(domain, events, actor, generation_id)
    return await command_response(
        domain, actor, domain.retry, key, generation_id, body.expectedVersion, status=202,
    )


@router.get("/{generation_id}/images/{image_id}")
async def image(generation_id: UUID, image_id: UUID, principal: Organizer,
                domain: Service, events: Events):
    actor = principal.userId
    await authorize_generation(domain, events, actor, generation_id)
    data, mime_type = await run_in_threadpool(domain.image, actor, generation_id, image_id)
    return Response(content=bytes(data), media_type=mime_type, headers=_PRIVATE)
