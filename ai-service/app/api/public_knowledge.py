"""Authenticated knowledge management endpoints."""
from typing import Annotated
from uuid import UUID

from fastapi import APIRouter, Depends, Header, Query, Request, Response
from fastapi.encoders import jsonable_encoder
from fastapi.responses import JSONResponse
from psycopg import sql

from app.api.schemas_knowledge import Create, Expected, Reindex, Review, Version, Withdraw
from app.core.errors import AiError
from app.integrations.event_access import EventAccessClient
from app.knowledge import repository
from app.knowledge.lifecycle import KnowledgeLifecycle
from app.persistence.db import create_pool, transaction
from app.security.service_token_client import ServiceTokenClient
from app.security.user_auth import Principal, require_user

router = APIRouter(prefix="/api/v1/ai/knowledge")
Key = Annotated[str, Header(alias="Idempotency-Key", min_length=1, max_length=64,
                            pattern=r"^[A-Za-z0-9._:-]+$")]


def access(request: Request, principal: Annotated[Principal, Depends(require_user)]):
    settings = request.app.state.settings
    if not settings.ai_enabled or not settings.ai_knowledge_enabled:
        raise AiError("AI_DISABLED", 503, "AI is disabled")
    if principal.role not in ("ADMIN", "ORGANIZER"):
        raise AiError("AI_FEATURE_FORBIDDEN", 403, "Knowledge operation forbidden")
    return principal


def domain(request: Request):
    pool = create_pool(request.app.state.settings)
    pool.open(wait=True)
    try:
        yield KnowledgeLifecycle(pool, request.app.state.settings)
    finally:
        pool.close()


def event_client(request: Request):
    settings = request.app.state.settings
    return EventAccessClient(settings, ServiceTokenClient(settings))


P = Annotated[Principal, Depends(access)]
D = Annotated[KnowledgeLifecycle, Depends(domain)]
E = Annotated[EventAccessClient, Depends(event_client)]


def missing():
    raise AiError("RESOURCE_NOT_FOUND", 404, "Resource not found")


async def authorize(doc, principal, events, mutation=False, review=False):
    if principal.role == "ADMIN":
        if (not mutation and doc["scope"] == "EVENT_OWNER_ONLY"
                and doc["owner_ref"] != principal.userId):
            missing()
        if mutation and doc["scope"] != "PLATFORM_PUBLIC" and not (
            review and doc["scope"] == "EVENT_PUBLIC"
        ):
            raise AiError("AI_FEATURE_FORBIDDEN", 403, "Knowledge operation forbidden")
        return
    if review or doc["scope"] == "PLATFORM_PUBLIC":
        missing()
    if not await events.manage(doc["event_id"], principal.userId):
        missing()
    if doc["owner_ref"] != principal.userId:
        missing()


def metadata(domain, document_id, deleted=False):
    with transaction(domain.pool) as conn:
        return repository.document(conn, document_id, include_deleted=deleted)


def detail(domain, document_id, principal, version=None):
    row = domain.detail(document_id, principal.userId, version,
                        reviewer=principal.role == "ADMIN")
    return {"id": row["id"], "title": row["title"], "sourceType": row["source_type"],
            "scope": row["scope"], "eventId": row["event_id"], "ownerRef": row["owner_ref"],
            "documentVersion": row["document_version"], "version": row["version"],
            "approvalStatus": row["approval_status"], "indexStatus": row["index_status"],
            "isActive": row["active_version"] == row["document_version"],
            "effectiveFrom": row["effective_from"], "effectiveTo": row["effective_to"],
            "locale": row["locale"], "checksum": row["checksum"], "text": row["text"],
            "createdAt": row["created_at"], "updatedAt": row["updated_at"],
            "reviewReason": row["review_reason"], "review": row["review"]}


@router.post("/documents")
async def create(body: Create, response: Response, principal: P, lifecycle: D,
                 events: E, key: Key):
    if body.scope == "PLATFORM_PUBLIC":
        if principal.role != "ADMIN" or body.eventId is not None:
            raise AiError("AI_FEATURE_FORBIDDEN", 403, "Knowledge operation forbidden")
    else:
        if principal.role != "ORGANIZER" or body.eventId is None:
            raise AiError("AI_FEATURE_FORBIDDEN", 403, "Knowledge operation forbidden")
        if not await events.manage(body.eventId, principal.userId):
            missing()
    result = lifecycle.create_document(
        actor=principal.userId, key=key, title=body.title, text=body.text, locale=body.locale,
        scope=body.scope, source_type=body.sourceType, event_id=body.eventId,
        owner_ref=principal.userId, effective_from=body.effectiveFrom,
        effective_to=body.effectiveTo)
    await authorize(metadata(lifecycle, result["id"]), principal, events)
    response.status_code = 200 if result.replayed else 201
    return detail(lifecycle, result["id"], principal)


@router.get("/documents")
async def listing(principal: P, lifecycle: D, events: E, scope: str | None = None,
                  eventId: UUID | None = None, status: str | None = None,
                  limit: int = Query(20, ge=1, le=50), cursor: str | None = None):
    clauses, params = [], []
    if principal.role == "ORGANIZER":
        clauses.append(sql.SQL("d.owner_ref=%s AND d.scope IN ('EVENT_PUBLIC','EVENT_OWNER_ONLY')"))
        params.append(principal.userId)
        with transaction(lifecycle.pool) as conn:
            candidates = conn.execute(
                "SELECT DISTINCT event_id FROM knowledge_documents "
                "WHERE owner_ref=%s AND deleted_at IS NULL AND event_id IS NOT NULL",
                (principal.userId,),
            ).fetchall()
        permitted = []
        for (candidate,) in candidates:
            if await events.manage(candidate, principal.userId):
                permitted.append(candidate)
        clauses.append(sql.SQL("d.event_id = ANY(%s::uuid[])"))
        params.append(permitted)
    else:
        clauses.append(sql.SQL("TRUE"))
    for column, value in (
        ("d.scope", scope), ("d.event_id", eventId), ("v.approval_status", status)
    ):
        if value is not None:
            clauses.append(sql.SQL(column + "=%s"))
            params.append(value)
    page = lifecycle.list(actor=principal.userId, predicate=sql.SQL(" AND ").join(clauses),
                          params=params, limit=limit, cursor=cursor,
                          reviewer=principal.role == "ADMIN")
    fields = ("id", "title", "sourceType", "scope", "eventId", "documentVersion", "version",
              "approvalStatus", "indexStatus", "isActive", "effectiveFrom", "effectiveTo",
              "locale", "createdAt", "updatedAt", "review")
    page["items"] = [{field: item[field] for field in fields} for item in page["items"]]
    return page


@router.get("/documents/{document_id}")
async def get_document(document_id: UUID, principal: P, lifecycle: D, events: E,
                       documentVersion: int | None = Query(None, ge=1)):
    await authorize(metadata(lifecycle, document_id), principal, events)
    return detail(lifecycle, document_id, principal, documentVersion)


@router.post("/documents/{document_id}/versions")
async def new_version(document_id: UUID, body: Version, response: Response, principal: P,
                      lifecycle: D, events: E, key: Key):
    await authorize(metadata(lifecycle, document_id), principal, events, mutation=True)
    result = lifecycle.create_version(
        actor=principal.userId, key=key, document_id=document_id,
        expected_version=body.expectedVersion, title=body.title, text=body.text, locale=body.locale,
        effective_from=body.effectiveFrom, effective_to=body.effectiveTo)
    await authorize(metadata(lifecycle, document_id), principal, events, mutation=True)
    response.status_code = 200 if result.replayed else 201
    return detail(lifecycle, document_id, principal)


async def change(operation, document_id, number, body, principal, lifecycle, events, key):
    await authorize(metadata(lifecycle, document_id), principal, events, mutation=True,
                    review=operation == "review")
    kwargs = dict(actor=principal.userId, key=key, document_id=document_id,
                  document_version=number, expected_version=body.expectedVersion)
    if operation == "review":
        kwargs.update(decision=body.decision, reason=body.reason)
    elif operation == "withdraw":
        kwargs["reason"] = body.reason
    elif operation == "submit":
        kwargs["ownership_verified"] = principal.role == "ORGANIZER"
    elif operation == "activate":
        kwargs["scope_valid"] = True
    getattr(lifecycle, operation)(**kwargs)
    await authorize(metadata(lifecycle, document_id), principal, events, mutation=True,
                    review=operation == "review")
    return detail(lifecycle, document_id, principal)


@router.post("/documents/{document_id}/versions/{number}/submit")
async def submit(document_id: UUID, number: int, body: Expected, principal: P, lifecycle: D,
                 events: E, key: Key):
    return await change("submit", document_id, number, body, principal, lifecycle, events, key)


@router.post("/documents/{document_id}/versions/{number}/review")
async def review(document_id: UUID, number: int, body: Review, principal: P, lifecycle: D,
                 events: E, key: Key):
    if principal.role != "ADMIN":
        raise AiError("AI_FEATURE_FORBIDDEN", 403, "Knowledge operation forbidden")
    return await change("review", document_id, number, body, principal, lifecycle, events, key)


@router.post("/documents/{document_id}/versions/{number}/activate")
async def activate(document_id: UUID, number: int, body: Expected, principal: P, lifecycle: D,
                   events: E, key: Key):
    return await change("activate", document_id, number, body, principal, lifecycle, events, key)


@router.post("/documents/{document_id}/versions/{number}/withdraw")
async def withdraw(document_id: UUID, number: int, body: Withdraw, principal: P, lifecycle: D,
                   events: E, key: Key):
    return await change("withdraw", document_id, number, body, principal, lifecycle, events, key)


@router.delete("/documents/{document_id}", status_code=204)
async def delete(document_id: UUID, principal: P, lifecycle: D, events: E, key: Key,
                 expectedVersion: int = Query(ge=1)):
    await authorize(metadata(lifecycle, document_id, deleted=True), principal, events,
                    mutation=True)
    lifecycle.delete(actor=principal.userId, key=key, document_id=document_id,
                     expected_version=expectedVersion)
    return Response(status_code=204)


@router.post("/documents/{document_id}/reindex")
async def reindex(document_id: UUID, body: Reindex, principal: P, lifecycle: D, events: E,
                  key: Key):
    await authorize(metadata(lifecycle, document_id), principal, events, mutation=True)
    result = lifecycle.reindex(actor=principal.userId, key=key, document_id=document_id,
        document_version=body.documentVersion, expected_version=body.expectedVersion)
    await authorize(metadata(lifecycle, document_id), principal, events, mutation=True)
    job = lifecycle.get_job(result["jobId"])
    payload = {"jobId": job["id"], "documentId": job["document_id"],
               "documentVersion": job["document_version"], "status": job["state"]}
    return JSONResponse(status_code=200 if result.replayed else 202,
        content=jsonable_encoder(payload),
        headers={"Location": f"/api/v1/ai/knowledge/jobs/{job['id']}"})


@router.get("/jobs/{job_id}")
async def get_job(job_id: UUID, principal: P, lifecycle: D, events: E):
    job = lifecycle.get_job(job_id)
    await authorize(metadata(lifecycle, job["document_id"]), principal, events)
    result = {"id": job["id"], "documentId": job["document_id"],
              "documentVersion": job["document_version"], "status": job["state"],
              "version": job["version"] + 1, "createdAt": job["created_at"],
              "updatedAt": job["updated_at"]}
    if job["error_code"] is not None:
        result["errorCode"] = job["error_code"]
    return result
