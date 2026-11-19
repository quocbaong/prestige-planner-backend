"""Fenced, durable ingestion of approved knowledge versions."""

import math
from datetime import UTC, datetime, timedelta
from uuid import uuid4

from psycopg.rows import dict_row

from app.knowledge.chunking import chunk, token_estimate
from app.knowledge.crypto import KnowledgeCipher
from app.knowledge.sanitize import SensitiveContent, sanitize
from app.persistence.db import serializable, transaction
from app.providers.errors import ProviderError
from app.providers.factory import get_embedding_provider
from app.usage import budget
from app.usage.pricing import BudgetUnavailable


class Ingestion:
    def __init__(self, pool, settings, pricing, owner, provider=None):
        self.pool, self.settings, self.pricing, self.owner = pool, settings, pricing, owner
        self.provider = provider
        self.cipher = KnowledgeCipher(settings.ai_knowledge_encryption_key.reveal(),
                                      settings.ai_knowledge_encryption_previous_keys.reveal())

    def claim(self):
        with transaction(self.pool) as conn, conn.cursor(row_factory=dict_row) as cur:
            # Serialize scope capacity decisions across all ingestion workers.
            cur.execute("SELECT pg_advisory_xact_lock(47003716002)")
            cur.execute("""
                SELECT j.* FROM ingestion_jobs j JOIN knowledge_documents d ON d.id=j.document_id
                WHERE j.next_attempt_at <= now() AND
                  (j.state='QUEUED' OR (j.state='RUNNING' AND j.lease_until <= now())
                   OR (j.state='FAILED' AND j.error_code='AI_BUDGET_UNAVAILABLE'))
                  AND (j.action='PURGE' OR (SELECT count(*) FROM ingestion_jobs active
                    JOIN knowledge_documents ad ON ad.id=active.document_id
                    WHERE active.state='RUNNING' AND active.lease_until > now()
                      AND active.action='INDEX' AND ad.scope=d.scope
                      AND ad.event_id IS NOT DISTINCT FROM d.event_id) < %s)
                ORDER BY j.next_attempt_at,j.created_at FOR UPDATE OF j SKIP LOCKED LIMIT 1
            """, (self.settings.ai_knowledge_max_active_jobs_per_scope,))
            job = cur.fetchone()
            if job is None:
                return None
            cur.execute("""
                UPDATE ingestion_jobs SET state='RUNNING',lease_owner=%s,
                    lease_until=now()+(%s * interval '1 second'),fencing_token=fencing_token+1,
                    attempts=attempts+1,version=version+1,updated_at=now()
                WHERE id=%s RETURNING *
            """, (self.owner, self.settings.ai_lease_seconds, job['id']))
            return cur.fetchone()

    def _lock(self, conn, job):
        return conn.execute(
            "SELECT id FROM ingestion_jobs WHERE id=%s AND state='RUNNING' AND lease_owner=%s "
            "AND fencing_token=%s AND lease_until > now() FOR UPDATE",
            (job['id'], self.owner, job['fencing_token']),
        ).fetchone() is not None

    def heartbeat(self, job):
        with transaction(self.pool) as conn:
            return conn.execute(
                "UPDATE ingestion_jobs SET lease_until=now()+(%s * interval '1 second') "
                "WHERE id=%s AND state='RUNNING' AND lease_owner=%s AND fencing_token=%s "
                "AND lease_until > now()", (self.settings.ai_lease_seconds, job['id'],
                                            self.owner, job['fencing_token'])
            ).rowcount == 1

    def _finish(self, conn, job, state, code=None, delay=0):
        conn.execute("UPDATE ingestion_jobs SET state=%s,error_code=%s,lease_owner=NULL,"
                     "lease_until=NULL,next_attempt_at=now()+(%s * interval '1 second'),"
                     "version=version+1,updated_at=now() WHERE id=%s",
                     (state, code, delay, job['id']))

    def _fail(self, job, code, transient=False):
        with transaction(self.pool) as conn:
            if not self._lock(conn, job):
                return
            retry = transient and job['attempts'] < 3
            self._finish(conn, job, 'QUEUED' if retry else ('DEAD' if transient else 'FAILED'),
                         code, 2 ** job['attempts'] if retry else
                         (60 if code == 'AI_BUDGET_UNAVAILABLE' else 0))
            if job['action'] == 'INDEX':
                conn.execute("UPDATE knowledge_document_versions SET index_status=%s,"
                             "updated_at=now() WHERE document_id=%s AND document_version=%s "
                             "AND approval_status='APPROVED'", ('QUEUED' if retry else 'FAILED',
                             job['document_id'], job['document_version']))

    def process(self, job):
        try:
            self._process(job)
        except SensitiveContent:
            self._fail(job, 'KNOWLEDGE_SENSITIVE_CONTENT')
        except BudgetUnavailable:
            self._fail(job, 'AI_BUDGET_UNAVAILABLE')
        except ProviderError as exc:
            self._fail(job, exc.code if exc.code in {'AI_TIMEOUT', 'AI_PROVIDER_UNAVAILABLE',
                       'AI_OUTPUT_INVALID'} else 'AI_PROVIDER_UNAVAILABLE', exc.retryable)
        except _IngestionError as exc:
            self._fail(job, exc.code)
        except Exception:
            # Never persist or log arbitrary exception text from source or provider data.
            self._fail(job, 'AI_PROVIDER_UNAVAILABLE', True)

    def _process(self, job):
        with transaction(self.pool) as conn, conn.cursor(row_factory=dict_row) as cur:
            if not self._lock(conn, job):
                return
            if job['action'] == 'PURGE':
                cur.execute('DELETE FROM knowledge_chunks WHERE document_id=%s AND '
                            'document_version=%s', (job['document_id'], job['document_version']))
                self._finish(conn, job, 'SUCCEEDED')
                return
            cur.execute("SELECT v.*,d.deleted_at FROM knowledge_document_versions v JOIN "
                        "knowledge_documents d ON d.id=v.document_id WHERE v.document_id=%s "
                        "AND v.document_version=%s FOR UPDATE OF d,v",
                        (job['document_id'], job['document_version']))
            version = cur.fetchone()
            if not version or version['deleted_at'] or version['approval_status'] != 'APPROVED':
                self._finish(conn, job, 'SUCCEEDED')
                return
            cur.execute("UPDATE knowledge_document_versions SET index_status='PROCESSING',"
                        "updated_at=now() WHERE document_id=%s AND document_version=%s",
                        (job['document_id'], job['document_version']))
        private = version['scope'] == 'EVENT_OWNER_ONLY'
        if private:
            try:
                if not self.cipher.available:
                    raise ValueError
                source = self.cipher.decrypt(bytes(version['text_ciphertext']), job['document_id'],
                                             job['document_version'], 'doc')
            except Exception:
                raise _IngestionError('KNOWLEDGE_KEY_UNAVAILABLE') from None
        else:
            source = version['text']
        parts = chunk(sanitize(source), self.settings.ai_rag_chunk_tokens,
                      self.settings.ai_rag_chunk_overlap)
        if (not parts or self.settings.gemini_embedding_dim != 768 or
                self.settings.embedding_dimensions != 768 or not job['embedding_version'] or
                job['embedding_version'] != self.settings.ai_embedding_index_version):
            raise _IngestionError('KNOWLEDGE_EMBEDDING_CONFIG_MISMATCH')
        vectors = []
        for part in parts:
            if not self.heartbeat(job):
                return
            if self.pricing is None:
                raise BudgetUnavailable()
            price = self.pricing.resolve('gemini', self.settings.gemini_embedding_model,
                                         datetime.now(UTC), conservative=True)
            reservation = serializable(self.pool, lambda conn, price=price, part=part:
                budget.reserve(
                conn, ingestion_job_id=job['id'], requester_ref='knowledge-ingestion',
                organization_ref=None, feature='KNOWLEDGE_EMBEDDING',
                amount=price.cost(embedding_tokens=token_estimate(part)),
                expires_at=datetime.now(UTC) + timedelta(minutes=10),
                daily_limit=self.settings.ai_daily_cost_limit))
            request_ref = str(uuid4())
            try:
                provider = self.provider or get_embedding_provider(self.settings)
                # Gemini's single-text embedContent supports output dimensionality; task type is
                # optional. NOT_VERIFIED: account-specific quotas and batch limits.
                result = provider.embed([part], self.settings)
            finally:
                serializable(self.pool, lambda conn, reservation=reservation,
                             request_ref=request_ref, price=price: budget.settle(
                    conn, reservation_id=reservation, provider_request_ref=request_ref,
                    execution_attempt=job['attempts'], price=price, usage=None,
                    ingestion_job_id=job['id']))
            if (result.model != self.settings.gemini_embedding_model or
                    result.version != self.settings.gemini_embedding_model or
                    result.dimensions != 768 or len(result.vectors) != 1 or
                    len(result.vectors[0]) != 768 or any(
                        not isinstance(x, int | float) or not math.isfinite(x)
                        for x in result.vectors[0])):
                raise _IngestionError('KNOWLEDGE_EMBEDDING_CONFIG_MISMATCH')
            vectors.append(result.vectors[0])
        with transaction(self.pool) as conn:
            if not self._lock(conn, job):
                return
            row = conn.execute("SELECT d.deleted_at,v.approval_status FROM knowledge_documents d "
                               "JOIN knowledge_document_versions v ON d.id=v.document_id "
                               "WHERE d.id=%s AND v.document_version=%s FOR UPDATE OF d,v",
                               (job['document_id'], job['document_version'])).fetchone()
            if not row or row[0] or row[1] != 'APPROVED':
                self._finish(conn, job, 'SUCCEEDED')
                return
            conn.execute('DELETE FROM knowledge_chunks WHERE document_id=%s AND '
                         'document_version=%s', (job['document_id'], job['document_version']))
            for index, (part, vector) in enumerate(zip(parts, vectors, strict=True)):
                blob = (self.cipher.encrypt(part, job['document_id'],
                                            job['document_version'], index)
                        if private else None)
                conn.execute("INSERT INTO knowledge_chunks (id,document_id,document_version,scope,"
                             "chunk_index,content,content_ciphertext,content_key_id,token_estimate,"
                             "embedding,embedding_provider,embedding_model,embedding_dim,"
                             "embedding_version) "
                             "VALUES (%s,%s,%s,%s,%s,%s,%s,%s,%s,%s::public.vector,%s,%s,%s,%s)",
                             (uuid4(), job['document_id'], job['document_version'],
                              version['scope'],
                              index, None if private else part, blob, blob[1:9] if blob else None,
                              token_estimate(part), str(vector), 'gemini', result.model, 768,
                              job['embedding_version']))
            conn.execute("UPDATE knowledge_document_versions SET index_status='READY',"
                         "updated_at=now() "
                         "WHERE document_id=%s AND document_version=%s",
                         (job['document_id'], job['document_version']))
            self._finish(conn, job, 'SUCCEEDED')


class _IngestionError(Exception):
    def __init__(self, code):
        self.code = code
