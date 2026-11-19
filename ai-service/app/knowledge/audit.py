"""Minimal audit records, without source content."""

from uuid import uuid4

from psycopg.types.json import Jsonb


def write(conn, document_id, document_version, action, actor, **detail):
    conn.execute(
        "INSERT INTO knowledge_audit (id, document_id, document_version, "
        "action, actor_ref, detail) "
        "VALUES (%s, %s, %s, %s, %s, %s)",
        (uuid4(), document_id, document_version, action, actor, Jsonb(detail)),
    )
