"""Current access decisions for content referenced by Chat messages."""
from datetime import UTC, datetime
from typing import Annotated
from uuid import UUID

from fastapi import APIRouter, Depends, Request
from psycopg.rows import dict_row
from pydantic import BaseModel, ConfigDict, Field

from app.core.errors import AiError
from app.integrations.event_access import EventAccessClient
from app.integrations.owner_reads import OwnerReadClient
from app.persistence.db import create_pool
from app.security.service_auth import require_service
from app.security.service_token_client import ServiceTokenClient

router = APIRouter(prefix="/internal/v1/content-access-checks")
Service = Annotated[dict, Depends(require_service(["chat-service"]))]


class Ref(BaseModel):
    model_config = ConfigDict(extra="forbid")
    owner: str = Field(min_length=1)
    resourceType: str = Field(min_length=1)
    resourceId: str = Field(min_length=1)
    revision: str = Field(min_length=1)
    accessScope: str = Field(min_length=1)


class Check(BaseModel):
    model_config = ConfigDict(extra="forbid")
    refs: list[Ref] = Field(min_length=1, max_length=100)
    subjectId: str | None = None


def document_states(settings, ids):
    if not ids:
        return {}
    pool = create_pool(settings)
    pool.open(wait=True)
    try:
        with pool.connection() as conn, conn.cursor(row_factory=dict_row) as cur:
            cur.execute("SELECT d.id,d.scope,d.deleted_at,v.document_version,v.approval_status "
                        "FROM knowledge_documents d LEFT JOIN knowledge_document_versions v "
                        "ON v.document_id=d.id WHERE d.id=ANY(%s::uuid[])", (ids,))
            return {(str(row['id']), str(row['document_version'])): row for row in cur.fetchall()}
    finally:
        pool.close()


def uuid_or_none(value):
    try:
        return UUID(value)
    except (ValueError, TypeError):
        return None


@router.post("")
async def check(body: Check, request: Request, service: Service):
    scope = service.get("scope", "")
    if not isinstance(scope, str) or "ai:content-access:check" not in scope.split():
        raise AiError("AI_FEATURE_FORBIDDEN", 403, "Forbidden")
    settings = request.app.state.settings
    ids = [value for ref in body.refs if ref.owner == "ai-service"
           and ref.resourceType == "DOCUMENT" and (value := uuid_or_none(ref.resourceId))]
    states = document_states(settings, ids)
    events = EventAccessClient(settings, ServiceTokenClient(settings))
    ownership = {}
    if body.subjectId:
        owners = OwnerReadClient(settings)
        for owner, resource_type in (("order", "ORDER"), ("ticket", "TICKET")):
            owner_ids = list(dict.fromkeys(
                str(value) for ref in body.refs
                if ref.owner == f"{owner}-service" and ref.resourceType == resource_type
                and ref.accessScope == "OWNER" and (value := uuid_or_none(ref.resourceId))
            ))
            for start in range(0, len(owner_ids), 50):
                try:
                    checked = await owners.check_ownership(owner, body.subjectId,
                                                           owner_ids[start:start + 50])
                    ownership.update({(owner, key): value for key, value in checked.items()})
                except Exception:
                    pass
    decisions = {}
    results = []
    for ref in body.refs:
        reason = "UNKNOWN"
        resource_id = uuid_or_none(ref.resourceId)
        if ref.owner == "ai-service" and ref.resourceType == "DOCUMENT" and resource_id:
            row = states.get((str(resource_id), ref.revision))
            if row:
                if row['deleted_at']:
                    reason = "DELETED"
                elif row['approval_status'] == "WITHDRAWN":
                    reason = "WITHDRAWN"
                elif (row['scope'] not in ("PLATFORM_PUBLIC", "EVENT_PUBLIC")
                      or ref.accessScope != "PUBLIC"):
                    reason = "FORBIDDEN"
                else:
                    reason = None
        elif ref.owner == "event-service" and ref.resourceType == "EVENT" and resource_id:
            if ref.accessScope != "PUBLIC":
                reason = "FORBIDDEN"
            else:
                if resource_id not in decisions:
                    try:
                        decision = await events.read_public(resource_id)
                        decisions[resource_id] = None if decision.allowed else "FORBIDDEN"
                    except AiError:
                        decisions[resource_id] = "UNKNOWN"
                reason = decisions[resource_id]
        elif (ref.owner, ref.resourceType, ref.accessScope) in (
            ("order-service", "ORDER", "OWNER"), ("ticket-service", "TICKET", "OWNER")
        ) and resource_id:
            owned = ownership.get((ref.owner.removesuffix("-service"), str(resource_id)))
            reason = None if owned is True else "FORBIDDEN" if owned is False else "UNKNOWN"
        results.append({"ref": ref.model_dump(), "available": reason is None, "reasonCode": reason})
    return {"checkedAt": datetime.now(UTC).isoformat(), "results": results}
