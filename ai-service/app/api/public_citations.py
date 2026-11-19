"""Read citations only after checking their current source access."""
from typing import Annotated
from uuid import UUID

from fastapi import APIRouter, Depends, Request
from psycopg.rows import dict_row

from app.core.errors import AiError
from app.integrations.event_access import EventAccessClient
from app.persistence.db import create_pool
from app.security.service_token_client import ServiceTokenClient
from app.security.user_auth import Principal, require_user

router = APIRouter(prefix="/api/v1/ai/citations")


@router.get("/{citation_id}")
async def citation(citation_id: UUID, request: Request,
                   principal: Annotated[Principal, Depends(require_user)]):
    settings = request.app.state.settings
    if not settings.ai_enabled or not settings.ai_rag_enabled:
        raise AiError("AI_DISABLED", 503, "AI is disabled")
    pool = create_pool(settings)
    pool.open(wait=True)
    try:
        with pool.connection() as conn, conn.cursor(row_factory=dict_row) as cur:
            cur.execute("SELECT c.*,d.deleted_at,d.scope AS current_scope,v.approval_status,"
                        "k.content FROM ai_citations c JOIN ai_runs r ON r.id=c.run_id "
                        "JOIN knowledge_documents d ON d.id=c.document_id "
                        "JOIN knowledge_document_versions v ON v.document_id=c.document_id "
                        "AND v.document_version=c.document_version "
                        "LEFT JOIN knowledge_chunks k ON k.id=c.chunk_id "
                        "WHERE c.id=%s AND r.requester_ref=%s", (citation_id, principal.userId))
            row = cur.fetchone()
    finally:
        pool.close()
    if not row:
        raise AiError("RESOURCE_NOT_FOUND", 404, "Resource not found")
    if row['deleted_at'] or row['approval_status'] == 'WITHDRAWN':
        raise AiError("AI_ARTIFACT_EXPIRED", 410, "Source no longer available")
    if row['current_scope'] not in ('PLATFORM_PUBLIC', 'EVENT_PUBLIC'):
        raise AiError("RESOURCE_NOT_FOUND", 404, "Resource not found")
    if row['current_scope'] == 'EVENT_PUBLIC':
        events = EventAccessClient(settings, ServiceTokenClient(settings))
        if not (await events.read_public(row['event_id'])).allowed:
            raise AiError("RESOURCE_NOT_FOUND", 404, "Resource not found")
    if row['chunk_id'] is None or row['content'] is None:
        raise AiError("RESOURCE_NOT_FOUND", 404, "Resource not found")
    return {"id": row['id'], "documentId": row['document_id'],
            "documentVersion": row['document_version'], "chunkId": row['chunk_id'],
            "title": row['title'], "sourceType": row['source_type'],
            "excerpt": row['content'][:500], "availability": "AVAILABLE"}
