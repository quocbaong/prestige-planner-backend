"""Transactional knowledge lifecycle, independent of the HTTP layer."""

import base64
import binascii
import json
from datetime import UTC, datetime
from uuid import UUID, uuid4

from psycopg import sql
from psycopg.rows import dict_row

from app.core.errors import AiError
from app.knowledge import audit, models
from app.knowledge import repository as repo
from app.knowledge.crypto import KnowledgeCipher
from app.persistence.db import serializable, transaction
from app.persistence.repositories import idempotency


class MutationResult(dict):
    def __init__(self, value, replayed):
        super().__init__(value)
        self.replayed = replayed


class KnowledgeLifecycle:
    def __init__(self, pool, settings):
        self.pool = pool
        self.settings = settings
        self.cipher = KnowledgeCipher(
            settings.ai_knowledge_encryption_key.reveal(),
            settings.ai_knowledge_encryption_previous_keys.reveal(),
        )

    def _private(self, scope):
        if scope == "EVENT_OWNER_ONLY" and not self.cipher.available:
            raise AiError(
                "AI_KNOWLEDGE_ENCRYPTION_UNAVAILABLE", 503, "Knowledge encryption unavailable"
            )

    def _mutation(self, actor, operation, key, body, work):
        models.key_valid(key)
        digest = idempotency.request_hash(json.loads(json.dumps(body, default=str)))

        def run(conn):
            if operation in ("knowledge.create_version", "knowledge.submit"):
                doc = repo.document(conn, body["document_id"])
                self._private(doc["scope"])
                if (
                    operation == "knowledge.submit"
                    and doc["scope"] == "EVENT_OWNER_ONLY"
                    and body["ownership_verified"] is not True
                ):
                    models.forbidden()
            existing = idempotency.lock_and_find(conn, actor, operation, key, digest)
            if existing:
                return MutationResult(json.loads(existing[1]), True)
            result = work(conn)
            result = json.loads(json.dumps(result, default=str))
            idempotency.record(conn, actor, operation, key, digest, json.dumps(result))
            return MutationResult(result, False)

        return serializable(self.pool, run)

    def _insert_version(self, conn, doc, number, title, text, locale, start, end):
        title, text, checksum, start, end = models.content(title, text, locale, start, end)
        self._private(doc["scope"])
        blob = (
            self.cipher.encrypt(text, doc["id"], number, "doc")
            if doc["scope"] == "EVENT_OWNER_ONLY"
            else None
        )
        conn.execute(
            "INSERT INTO knowledge_document_versions "
            "(document_id,document_version,scope,title,text,text_ciphertext,text_key_id,"
            "locale,checksum,approval_status,index_status,effective_from,effective_to) "
            "VALUES (%s,%s,%s,%s,%s,%s,%s,%s,%s,'DRAFT','NOT_INDEXED',%s,%s)",
            (
                doc["id"],
                number,
                doc["scope"],
                title,
                None if blob else text,
                blob,
                blob[1:9] if blob else None,
                locale,
                checksum,
                start,
                end,
            ),
        )

    def _job(self, conn, doc, number, action):
        return repo.enqueue(
            conn,
            doc,
            number,
            action,
            self.settings.ai_embedding_index_version,
            self.settings.ai_knowledge_max_active_jobs_per_scope,
        )

    def create_document(
        self,
        *,
        actor,
        key,
        title,
        text,
        locale,
        scope,
        source_type,
        event_id=None,
        owner_ref=None,
        effective_from=None,
        effective_to=None,
    ):
        body = locals().copy()
        body.pop("self")
        body.pop("key")
        if scope not in ("PLATFORM_PUBLIC", "EVENT_PUBLIC", "EVENT_OWNER_ONLY"):
            models.invalid("scope")
        if (scope == "PLATFORM_PUBLIC") != (event_id is None):
            models.invalid("eventId")
        if source_type not in ("PLATFORM_FAQ", "EVENT_FAQ", "EVENT_POLICY", "EVENT_CONTENT"):
            models.invalid("sourceType")
        self._private(scope)
        title, text, _, effective_from, effective_to = models.content(
            title, text, locale, effective_from, effective_to
        )
        body.update(
            title=title, text=text, effective_from=effective_from, effective_to=effective_to
        )

        def work(conn):
            if event_id is not None:
                count = conn.execute(
                    "SELECT count(*) FROM knowledge_documents WHERE event_id=%s "
                    "AND deleted_at IS NULL",
                    (event_id,),
                ).fetchone()[0]
                if count >= self.settings.ai_knowledge_max_sources_per_event:
                    models.invalid("eventId", "SOURCE_LIMIT_REACHED")
            doc = {"id": uuid4(), "scope": scope, "event_id": event_id}
            conn.execute(
                "INSERT INTO knowledge_documents "
                "(id,scope,event_id,source_type,owner_ref,created_by,version) "
                "VALUES (%s,%s,%s,%s,%s,%s,1)",
                (doc["id"], scope, event_id, source_type, owner_ref, actor),
            )
            self._insert_version(conn, doc, 1, title, text, locale, effective_from, effective_to)
            audit.write(conn, doc["id"], 1, "CREATE", actor, toState="DRAFT")
            return {"id": doc["id"], "documentVersion": 1, "version": 1}

        return self._mutation(actor, "knowledge.create", key, body, work)

    def create_version(
        self,
        *,
        actor,
        key,
        document_id,
        expected_version,
        title,
        text,
        locale,
        effective_from=None,
        effective_to=None,
    ):
        body = locals().copy()
        body.pop("self")
        body.pop("key")
        title, text, _, effective_from, effective_to = models.content(
            title, text, locale, effective_from, effective_to
        )
        body.update(
            title=title, text=text, effective_from=effective_from, effective_to=effective_to
        )

        def work(conn):
            doc = repo.document(conn, document_id)
            self._private(doc["scope"])
            latest = repo.version(conn, document_id)
            repo.bump(conn, doc, expected_version)
            if latest["approval_status"] not in ("DRAFT", "REJECTED"):
                models.forbidden()
            number = latest["document_version"] + 1
            self._insert_version(
                conn, doc, number, title, text, locale, effective_from, effective_to
            )
            audit.write(conn, document_id, number, "CREATE_VERSION", actor, toState="DRAFT")
            return {"id": document_id, "documentVersion": number, "version": expected_version + 1}

        return self._mutation(actor, "knowledge.create_version", key, body, work)

    def submit(
        self,
        *,
        actor,
        key,
        document_id,
        document_version,
        expected_version,
        ownership_verified=False,
    ):
        body = locals().copy()
        body.pop("self")
        body.pop("key")

        def work(conn):
            doc = repo.document(conn, document_id)
            self._private(doc["scope"])
            ver = repo.version(conn, document_id, document_version)
            repo.bump(conn, doc, expected_version)
            if ver["approval_status"] != "DRAFT":
                models.forbidden()
            private = doc["scope"] == "EVENT_OWNER_ONLY"
            if private and ownership_verified is not True:
                models.forbidden()
            state = "APPROVED" if private else "PENDING_REVIEW"
            conn.execute(
                "UPDATE knowledge_document_versions SET approval_status=%s, "
                "submitted_by=%s, approval_exemption=%s, updated_at=now() "
                "WHERE document_id=%s AND document_version=%s",
                (state, actor, private, document_id, document_version),
            )
            if private:
                self._job(conn, doc, document_version, "INDEX")
            audit.write(
                conn,
                document_id,
                document_version,
                "SUBMIT",
                actor,
                fromState="DRAFT",
                toState=state,
                **({"exemption": "OWNER_VERIFIED"} if private else {}),
            )
            return {
                "id": document_id,
                "documentVersion": document_version,
                "version": expected_version + 1,
                "approvalStatus": state,
            }

        return self._mutation(actor, "knowledge.submit", key, body, work)

    def review(
        self, *, actor, key, document_id, document_version, expected_version, decision, reason
    ):
        body = locals().copy()
        body.pop("self")
        body.pop("key")
        if decision not in ("APPROVE", "REJECT"):
            models.invalid("decision")
        if not isinstance(reason, str) or not 10 <= len(reason.strip()) <= 1000:
            models.invalid("reason")

        def work(conn):
            doc = repo.document(conn, document_id)
            ver = repo.version(conn, document_id, document_version)
            repo.bump(conn, doc, expected_version)
            if ver["approval_status"] != "PENDING_REVIEW":
                models.forbidden()
            flags = models.review_flags(
                ver["approval_status"],
                doc["created_by"],
                ver["submitted_by"],
                actor,
                self.settings.ai_knowledge_self_review_enabled,
            )
            if not flags["canReview"]:
                models.forbidden()
            state = "APPROVED" if decision == "APPROVE" else "REJECTED"
            conn.execute(
                "UPDATE knowledge_document_versions SET approval_status=%s, "
                "review_reason=%s, reviewed_by=%s, updated_at=now() "
                "WHERE document_id=%s AND document_version=%s",
                (state, reason.strip(), actor, document_id, document_version),
            )
            if decision == "APPROVE":
                self._job(conn, doc, document_version, "INDEX")
            audit.write(
                conn,
                document_id,
                document_version,
                "REVIEW",
                actor,
                fromState="PENDING_REVIEW",
                toState=state,
                **({"exemption": "SELF_REVIEW"} if flags["selfReviewException"] else {}),
            )
            return {
                "id": document_id,
                "documentVersion": document_version,
                "version": expected_version + 1,
                "approvalStatus": state,
            }

        return self._mutation(actor, "knowledge.review", key, body, work)

    def activate(
        self, *, actor, key, document_id, document_version, expected_version, scope_valid=False
    ):
        body = locals().copy()
        body.pop("self")
        body.pop("key")

        def work(conn):
            doc = repo.document(conn, document_id)
            ver = repo.version(conn, document_id, document_version)
            repo.bump(conn, doc, expected_version)
            now = datetime.now(UTC)
            if (
                scope_valid is not True
                or ver["approval_status"] != "APPROVED"
                or ver["index_status"] != "READY"
                or (ver["effective_from"] and ver["effective_from"] > now)
                or (ver["effective_to"] and ver["effective_to"] <= now)
            ):
                models.forbidden()
            conn.execute(
                "UPDATE knowledge_documents SET active_version=%s WHERE id=%s",
                (document_version, document_id),
            )
            audit.write(
                conn,
                document_id,
                document_version,
                "ACTIVATE",
                actor,
                previousVersion=doc["active_version"],
            )
            return {
                "id": document_id,
                "documentVersion": document_version,
                "version": expected_version + 1,
            }

        return self._mutation(actor, "knowledge.activate", key, body, work)

    def withdraw(self, *, actor, key, document_id, document_version, expected_version, reason):
        body = locals().copy()
        body.pop("self")
        body.pop("key")
        if not isinstance(reason, str) or not 1 <= len(reason.strip()) <= 1000:
            models.invalid("reason")

        def work(conn):
            doc = repo.document(conn, document_id)
            ver = repo.version(conn, document_id, document_version)
            repo.bump(conn, doc, expected_version)
            if ver["approval_status"] != "APPROVED":
                models.forbidden()
            conn.execute(
                "UPDATE knowledge_document_versions SET approval_status='WITHDRAWN', "
                "withdrawn_at=now(), updated_at=now() "
                "WHERE document_id=%s AND document_version=%s",
                (document_id, document_version),
            )
            conn.execute(
                "UPDATE knowledge_documents SET active_version=NULL "
                "WHERE id=%s AND active_version=%s",
                (document_id, document_version),
            )
            self._job(conn, doc, document_version, "PURGE")
            repo.invalidate(conn, document_id, "WITHDRAWN")
            audit.write(
                conn,
                document_id,
                document_version,
                "WITHDRAW",
                actor,
                fromState="APPROVED",
                toState="WITHDRAWN",
            )
            return {
                "id": document_id,
                "documentVersion": document_version,
                "version": expected_version + 1,
                "approvalStatus": "WITHDRAWN",
            }

        return self._mutation(actor, "knowledge.withdraw", key, body, work)

    def delete(self, *, actor, key, document_id, expected_version):
        body = locals().copy()
        body.pop("self")
        body.pop("key")

        def work(conn):
            doc = repo.document(conn, document_id, include_deleted=True)
            if doc["deleted_at"]:
                return {"id": document_id}
            repo.bump(conn, doc, expected_version)
            versions = conn.execute(
                "SELECT document_version FROM knowledge_document_versions WHERE document_id=%s",
                (document_id,),
            ).fetchall()
            conn.execute(
                "UPDATE knowledge_documents SET active_version=NULL, deleted_at=now() WHERE id=%s",
                (document_id,),
            )
            for (number,) in versions:
                self._job(conn, doc, number, "PURGE")
                audit.write(conn, document_id, number, "DELETE", actor)
            repo.invalidate(conn, document_id, "DELETED")
            return {"id": document_id}

        return self._mutation(actor, "knowledge.delete", key, body, work)

    def reindex(self, *, actor, key, document_id, document_version, expected_version):
        body = locals().copy()
        body.pop("self")
        body.pop("key")

        def work(conn):
            doc = repo.document(conn, document_id)
            repo.version(conn, document_id, document_version)
            repo.bump(conn, doc, expected_version)
            job = self._job(conn, doc, document_version, "INDEX")
            audit.write(conn, document_id, document_version, "REINDEX", actor)
            return {
                "jobId": job,
                "documentId": document_id,
                "documentVersion": document_version,
                "version": expected_version + 1,
            }

        return self._mutation(actor, "knowledge.reindex", key, body, work)

    def detail(self, document_id, actor, document_version=None, reviewer=False):
        with transaction(self.pool) as conn:
            doc = repo.document(conn, document_id)
            ver = repo.version(conn, document_id, document_version)
            if doc["scope"] == "EVENT_OWNER_ONLY":
                if actor != doc["owner_ref"]:
                    models.forbidden()
                self._private(doc["scope"])
                ver["text"] = self.cipher.decrypt(
                    bytes(ver["text_ciphertext"]), document_id, ver["document_version"], "doc"
                )
            ver.pop("text_ciphertext")
            ver.pop("text_key_id")
            ver["review"] = models.review_flags(
                ver["approval_status"],
                doc["created_by"],
                ver["submitted_by"],
                actor,
                self.settings.ai_knowledge_self_review_enabled,
                reviewer,
            )
            return {**doc, **ver}

    def list(self, *, actor, predicate, params=(), limit=20, cursor=None, reviewer=False):
        if not 1 <= limit <= 50 or not isinstance(predicate, sql.Composable):
            models.invalid("limit")
        try:
            after = UUID(base64.urlsafe_b64decode(cursor.encode()).decode()) if cursor else None
        except (ValueError, UnicodeError, binascii.Error):
            models.invalid("cursor")
        query = (
            sql.SQL(
                "SELECT d.id,d.source_type,d.scope,d.event_id,d.version,d.active_version, "
                "d.created_by,d.created_at AS doc_created_at,d.updated_at AS doc_updated_at, "
                "v.document_version,v.title,v.locale,v.approval_status,v.index_status, "
                "v.effective_from,v.effective_to,v.submitted_by "
                "FROM knowledge_documents d JOIN LATERAL "
                "(SELECT * FROM knowledge_document_versions WHERE document_id=d.id "
                "ORDER BY document_version DESC LIMIT 1) v ON true "
                "WHERE d.deleted_at IS NULL AND ("
            )
            + predicate
            + sql.SQL(") AND (%s::uuid IS NULL OR d.id > %s) ORDER BY d.id LIMIT %s")
        )
        with transaction(self.pool) as conn, conn.cursor(row_factory=dict_row) as cur:
            cur.execute(query, (*params, after, after, limit + 1))
            rows = cur.fetchall()
        items = []
        for row in rows[:limit]:
            items.append(
                {
                    "id": row["id"],
                    "title": row["title"],
                    "sourceType": row["source_type"],
                    "scope": row["scope"],
                    "eventId": row["event_id"],
                    "documentVersion": row["document_version"],
                    "version": row["version"],
                    "approvalStatus": row["approval_status"],
                    "indexStatus": row["index_status"],
                    "isActive": row["active_version"] == row["document_version"],
                    "effectiveFrom": row["effective_from"],
                    "effectiveTo": row["effective_to"],
                    "locale": row["locale"],
                    "createdAt": row["doc_created_at"],
                    "updatedAt": row["doc_updated_at"],
                    "review": models.review_flags(
                        row["approval_status"],
                        row["created_by"],
                        row["submitted_by"],
                        actor,
                        self.settings.ai_knowledge_self_review_enabled,
                        reviewer,
                    ),
                }
            )
        more = len(rows) > limit
        next_cursor = (
            base64.urlsafe_b64encode(str(rows[limit - 1]["id"]).encode()).decode() if more else None
        )
        return {"items": items, "nextCursor": next_cursor, "hasMore": more}

    def get_job(self, job_id):
        with transaction(self.pool) as conn, conn.cursor(row_factory=dict_row) as cur:
            cur.execute("SELECT * FROM ingestion_jobs WHERE id=%s", (job_id,))
            row = cur.fetchone()
            if not row:
                raise AiError("RESOURCE_NOT_FOUND", 404, "Resource not found")
            return row
