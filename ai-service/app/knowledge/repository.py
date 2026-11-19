"""SQL primitives for knowledge lifecycle transactions."""

from uuid import uuid4

from psycopg.rows import dict_row
from psycopg.types.json import Jsonb

from app.core.errors import AiError


def document(conn, doc_id, include_deleted=False):
    with conn.cursor(row_factory=dict_row) as cur:
        cur.execute("SELECT * FROM knowledge_documents WHERE id=%s FOR UPDATE", (doc_id,))
        row = cur.fetchone()
    if not row or (row["deleted_at"] and not include_deleted):
        raise AiError("RESOURCE_NOT_FOUND", 404, "Resource not found")
    return row


def version(conn, doc_id, number=None):
    with conn.cursor(row_factory=dict_row) as cur:
        cur.execute(
            "SELECT * FROM knowledge_document_versions WHERE document_id=%s "
            "AND (%s::integer IS NULL OR document_version=%s) "
            "ORDER BY document_version DESC LIMIT 1",
            (doc_id, number, number),
        )
        row = cur.fetchone()
    if not row:
        raise AiError("RESOURCE_NOT_FOUND", 404, "Resource not found")
    return row


def bump(conn, doc, expected):
    if doc["version"] != expected:
        raise AiError("VERSION_CONFLICT", 409, "Version conflict")
    conn.execute(
        "UPDATE knowledge_documents SET version=version+1, updated_at=now() WHERE id=%s",
        (doc["id"],),
    )


def enqueue(conn, doc, number, action, embedding_version, limit):
    if action == "INDEX" and version(conn, doc["id"], number)["approval_status"] != "APPROVED":
        raise AiError("AI_FEATURE_FORBIDDEN", 403, "Knowledge operation forbidden")
    row = conn.execute(
        "SELECT id FROM ingestion_jobs WHERE document_id=%s AND "
        "document_version=%s AND action=%s AND embedding_version=%s",
        (doc["id"], number, action, embedding_version),
    ).fetchone()
    if row:
        return row[0]
    if action == "INDEX":
        count = conn.execute(
            "SELECT count(*) FROM ingestion_jobs j JOIN knowledge_documents d "
            "ON d.id=j.document_id WHERE d.scope=%s AND "
            "d.event_id IS NOT DISTINCT FROM %s AND j.action='INDEX' "
            "AND j.state IN ('QUEUED','RUNNING')",
            (doc["scope"], doc["event_id"]),
        ).fetchone()[0]
        if count >= limit:
            raise AiError("AI_CONCURRENCY_LIMIT", 429, "Knowledge job limit reached")
    job = uuid4()
    conn.execute(
        "INSERT INTO ingestion_jobs (id,document_id,document_version,action,"
        "embedding_version,state) VALUES (%s,%s,%s,%s,%s,'QUEUED')",
        (job, doc["id"], number, action, embedding_version),
    )
    if action == "INDEX":
        conn.execute(
            "UPDATE knowledge_document_versions SET index_status=CASE WHEN "
            "index_status='READY' THEN 'READY' ELSE 'QUEUED' END, "
            "updated_at=now() WHERE document_id=%s AND document_version=%s",
            (doc["id"], number),
        )
    return job


def invalidate(conn, doc_id, reason):
    refs = [{"owner": "ai-service", "resourceType": "DOCUMENT", "resourceId": str(doc_id)}]
    conn.execute(
        "INSERT INTO knowledge_invalidation_outbox (event_id,refs,reason,status) "
        "VALUES (%s,%s,%s,'PENDING')",
        (uuid4(), Jsonb(refs), reason),
    )
