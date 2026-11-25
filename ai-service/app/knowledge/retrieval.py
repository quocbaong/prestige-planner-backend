"""Public hybrid retrieval. ACL is materialized before either ranking is calculated."""
import asyncio
import math
from dataclasses import dataclass
from datetime import UTC, datetime, timedelta
from uuid import UUID, uuid4

from app.knowledge.chunking import token_estimate
from app.knowledge.sanitize import sanitize
from app.persistence.db import serializable, transaction
from app.providers.factory import get_embedding_provider
from app.usage import budget
from app.usage.pricing import BudgetUnavailable


@dataclass(frozen=True)
class Scopes:
    platform: bool
    event_id: UUID | None = None
    event_scope_checked: bool = False
    event_revision: str | None = None


async def build_scopes(context_refs, authorization_mode, event_client):
    # Both modes read only PUBLIC knowledge; a personal run must still answer policy questions.
    if authorization_mode not in ("PUBLIC_RAG", "DELEGATED"):
        return Scopes(False)
    if not context_refs:
        return Scopes(True)
    if len(context_refs) != 1 or set(context_refs[0]) != {"type", "eventId"} or (
        context_refs[0]["type"] != "EVENT"
    ):
        raise ValueError("invalid pinned context")
    event_id = UUID(str(context_refs[0]["eventId"]))
    try:
        decision = await event_client.read_public(event_id)
    except Exception:
        return Scopes(True)
    if not decision.allowed:
        return Scopes(True)
    return Scopes(True, event_id, True, decision.revision)


def budgeted_embedding(pool, settings, pricing, run_id, query, requester_ref,
                       organization_ref=None, organization_limit=None, provider=None):
    """Reserve before the provider call and settle even when it fails."""
    if pricing is None or not run_id:
        raise BudgetUnavailable()
    def call(query):
        price = pricing.resolve("gemini", settings.gemini_embedding_model, datetime.now(UTC),
                                conservative=True)
        reservation = serializable(pool, lambda conn: budget.reserve(
            conn, run_id=run_id, requester_ref=requester_ref, organization_ref=organization_ref,
            organization_limit=organization_limit, feature="QUERY_EMBEDDING",
            amount=price.cost(embedding_tokens=token_estimate(query)),
            expires_at=datetime.now(UTC) + timedelta(minutes=10),
            daily_limit=settings.ai_daily_cost_limit))
        try:
            return (provider or get_embedding_provider(settings)).embed([query], settings)
        finally:
            serializable(pool, lambda conn: budget.settle(
                conn, reservation_id=reservation, provider_request_ref=str(uuid4()),
                execution_attempt=1, price=price, usage=None))
    return query_embedding(settings, query, call).vectors[0]


def query_embedding(settings, query, call):
    """Prepare and validate a query embedding, leaving accounting to the caller."""
    query = sanitize(query)
    if (settings.embedding_provider != "gemini" or settings.embedding_dimensions != 768
            or settings.gemini_embedding_dim != 768 or not settings.ai_embedding_index_version):
        raise ValueError("embedding configuration mismatch")
    result = call(query)
    if (result.model != settings.gemini_embedding_model or result.version != result.model
            or result.dimensions != 768 or len(result.vectors) != 1
            or len(result.vectors[0]) != 768 or any(
                type(x) not in (int, float) or not math.isfinite(x) for x in result.vectors[0])):
        raise ValueError("embedding identity mismatch")
    return result


_ALLOWED = """
  SELECT c.id, c.document_id, c.document_version, v.title, d.source_type,
         d.scope, d.event_id, c.content, c.content_normalized, c.embedding
  FROM knowledge_documents d
  JOIN knowledge_document_versions v ON v.document_id=d.id AND v.document_version=d.active_version
  JOIN knowledge_chunks c ON c.document_id=v.document_id AND c.document_version=v.document_version
  WHERE d.deleted_at IS NULL AND v.approval_status='APPROVED' AND v.index_status='READY'
    AND v.withdrawn_at IS NULL AND (v.effective_from IS NULL OR v.effective_from <= %(now)s)
    AND (v.effective_to IS NULL OR %(now)s < v.effective_to)
    AND ((%(platform)s AND d.scope='PLATFORM_PUBLIC') OR
         (d.scope='EVENT_PUBLIC' AND d.event_id=%(event_id)s))
    AND c.scope=d.scope AND c.embedding_version=%(version)s AND c.embedding_dim=768
    AND c.embedding_provider='gemini' AND c.embedding_model=%(model)s AND c.content IS NOT NULL
"""

_COUNT_SQL = "SELECT count(*) FROM (" + _ALLOWED + ") eligible"
_SQL = "WITH allowed AS MATERIALIZED (" + _ALLOWED + """
), keyword AS (
  SELECT id, row_number() OVER (ORDER BY greatest(
    similarity(content_normalized, ai_unaccent(lower(%(query)s))),
    word_similarity(ai_unaccent(lower(%(query)s)), content_normalized)) DESC, id) AS rank
  FROM allowed
), vector_rank AS (
  SELECT id, row_number() OVER (ORDER BY embedding <=> %(vector)s::public.vector, id) AS rank
  FROM allowed WHERE %(vector)s::public.vector IS NOT NULL AND embedding IS NOT NULL
)
SELECT a.id, a.document_id, a.document_version, a.title, a.source_type, a.scope, a.event_id,
       a.content
FROM allowed a JOIN keyword k ON k.id=a.id LEFT JOIN vector_rank v ON v.id=a.id
ORDER BY (1.0 / (%(rrf_k)s + k.rank) +
          COALESCE  (1.0 / (%(rrf_k)s + v.rank), 0)) DESC, a.id
LIMIT %(top_k)s
"""


@dataclass(frozen=True)
class RetrievalResult:
    chunks: list
    event_scope_checked: bool
    event_revision: str | None
    embedding_failure_reason: str | None


async def retrieve(pool, settings, event_client, query, context_refs, authorization_mode, now,
                   run_id, embedding_hook, top_k=None, rrf_k=60):
    if not settings.ai_rag_enabled:
        raise ValueError("RAG disabled")
    if now.tzinfo is None or not settings.ai_embedding_index_version:
        raise ValueError("invalid retrieval configuration")
    top_k = settings.ai_rag_top_k if top_k is None else top_k
    if top_k < 1 or rrf_k < 1:
        raise ValueError("invalid ranking configuration")
    scopes = await build_scopes(context_refs, authorization_mode, event_client)
    params = {"now": now, "platform": scopes.platform, "event_id": scopes.event_id,
              "version": settings.ai_embedding_index_version,
              "model": settings.gemini_embedding_model}
    def count_candidates():
        with transaction(pool) as conn:
            return conn.execute(_COUNT_SQL, params).fetchone()[0]

    count = await asyncio.to_thread(count_candidates)
    if not count:
        return RetrievalResult([], scopes.event_scope_checked, scopes.event_revision, None)
    vector, reason = None, None
    if scopes.platform:
        try:
            vector = await asyncio.to_thread(embedding_hook, run_id, query)
            if len(vector) != 768 or any(type(x) not in (int, float) or not math.isfinite(x)
                                         for x in vector):
                raise ValueError("invalid vector")
        except Exception as exc:
            code = getattr(exc, "code", None)
            reason = code if code in {"AI_BUDGET_UNAVAILABLE", "AI_TIMEOUT",
                                      "AI_PROVIDER_UNAVAILABLE", "AI_OUTPUT_INVALID"} else (
                                          "AI_PROVIDER_UNAVAILABLE")
            vector = None
    def rank_candidates():
        with transaction(pool) as conn:
            return conn.execute(_SQL, {"now": now, "platform": scopes.platform,
                "event_id": scopes.event_id, "version": settings.ai_embedding_index_version,
                "model": settings.gemini_embedding_model, "query": query,
                "vector": str(vector) if vector is not None else None,
                "rrf_k": rrf_k, "top_k": top_k}).fetchall()

    rows = await asyncio.to_thread(rank_candidates)
    return RetrievalResult(rows, scopes.event_scope_checked, scopes.event_revision, reason)
