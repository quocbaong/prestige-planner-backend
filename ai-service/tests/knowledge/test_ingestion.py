import base64
import os
from dataclasses import replace
from decimal import Decimal
from uuid import uuid4

import psycopg
import pytest
from app.config import Secret, Settings
from app.knowledge.ingestion import Ingestion
from app.knowledge.lifecycle import KnowledgeLifecycle
from app.persistence.migrate import MIGRATIONS_DIR, load_migrations, migrate
from app.providers.base import EmbeddingResult, Usage
from app.providers.errors import TransientProviderError
from app.usage.pricing import Pricing
from psycopg import sql
from psycopg.conninfo import make_conninfo
from psycopg_pool import ConnectionPool


@pytest.fixture
def database():
    dsn = os.getenv('AI_DB_TEST_DSN')
    if not dsn:
        pytest.skip('AI_DB_TEST_DSN is not set')
    schema = 'ingest_' + uuid4().hex
    with psycopg.connect(dsn, autocommit=True) as conn:
        conn.execute(sql.SQL('CREATE SCHEMA {}').format(sql.Identifier(schema)))
        conn.execute(sql.SQL('SET search_path TO {}, public').format(sql.Identifier(schema)))
        migrate(conn, load_migrations(MIGRATIONS_DIR))
    pool = ConnectionPool(make_conninfo(dsn, options=f'-c search_path={schema},public'), open=True)
    pool.wait()
    yield pool
    pool.close()
    with psycopg.connect(dsn, autocommit=True) as conn:
        conn.execute(sql.SQL('DROP SCHEMA {} CASCADE').format(sql.Identifier(schema)))


class Provider:
    def __init__(self, callback=None, dimension=768, model='gemini-embedding-001'):
        self.calls = []
        self.callback, self.dimension, self.model = callback, dimension, model

    def embed(self, texts, config):
        self.calls.extend(texts)
        if self.callback:
            self.callback()
        return EmbeddingResult([[0.1] * self.dimension], self.model, self.dimension,
                               self.model, Usage())


def setup_job(database, text, private=False):
    settings = Settings(ai_embedding_index_version='v1', ai_daily_cost_limit=Decimal('5'),
                        ai_knowledge_encryption_key=Secret(base64.b64encode(b'x' * 32).decode()))
    service = KnowledgeLifecycle(database, settings)
    args = dict(actor='owner', key='create', title='title', text=text, locale='vi-VN',
                scope='EVENT_OWNER_ONLY' if private else 'PLATFORM_PUBLIC',
                source_type='EVENT_FAQ' if private else 'PLATFORM_FAQ')
    if private:
        args.update(event_id=uuid4(), owner_ref='owner')
    doc = service.create_document(**args)['id']
    service.submit(actor='owner', key='submit', document_id=doc, document_version=1,
                   expected_version=1, ownership_verified=private)
    if not private:
        service.review(actor='reviewer', key='review', document_id=doc, document_version=1,
                       expected_version=2, decision='APPROVE', reason='review approved')
    return doc, settings


@pytest.mark.integration
@pytest.mark.parametrize('text', ['api_key=abcdefghijklmnop123456',
                                  'eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxIn0.signature',
                                  'payment_token=abcdef123456'])
def test_secret_never_embedded(database, text):
    doc, settings = setup_job(database, text)
    provider = Provider()
    worker = Ingestion(database, settings, Pricing.load('config/pricing.example.json'), 'worker',
                       provider)
    job = worker.claim()
    worker.process(job)
    with database.connection() as conn:
        assert conn.execute('SELECT state,error_code FROM ingestion_jobs WHERE id=%s',
                            (job['id'],)).fetchone() == ('FAILED', 'KNOWLEDGE_SENSITIVE_CONTENT')
    assert not provider.calls


@pytest.mark.integration
@pytest.mark.parametrize('mode', ['ready', 'private', 'missing_key', 'unknown_key', 'dimension',
                                  'model', 'withdrawn', 'budget', 'stale'])
def test_ingestion_outcomes(database, mode):
    doc, settings = setup_job(database, 'Liên hệ test@example.com 0901234567',
                              private=mode in ('private', 'missing_key', 'unknown_key'))
    if mode == 'missing_key':
        settings = replace(settings, ai_knowledge_encryption_key=Secret(''))
    if mode == 'unknown_key':
        settings = replace(settings, ai_knowledge_encryption_key=Secret(
            base64.b64encode(b'y' * 32).decode()))

    def change_state():
        with database.connection() as conn:
            if mode == 'withdrawn':
                conn.execute("UPDATE knowledge_document_versions SET approval_status='WITHDRAWN' "
                             "WHERE document_id=%s", (doc,))
            if mode == 'stale':
                conn.execute("UPDATE ingestion_jobs SET fencing_token=fencing_token+1 "
                             "WHERE document_id=%s", (doc,))

    provider = Provider(change_state, 767 if mode == 'dimension' else 768,
                        'other' if mode == 'model' else 'gemini-embedding-001')
    pricing = None if mode == 'budget' else Pricing.load('config/pricing.example.json')
    worker = Ingestion(database, settings, pricing, 'worker', provider)
    job = worker.claim()
    worker.process(job)
    with database.connection() as conn:
        state, code = conn.execute('SELECT state,error_code FROM ingestion_jobs WHERE id=%s',
                                   (job['id'],)).fetchone()
        chunks = conn.execute('SELECT content,content_ciphertext FROM knowledge_chunks '
                              'WHERE document_id=%s', (doc,)).fetchall()
        usage = conn.execute('SELECT state FROM ai_usage_events WHERE ingestion_job_id=%s',
                             (job['id'],)).fetchall()
    if mode in ('ready', 'private'):
        assert state == 'SUCCEEDED' and len(chunks) == 1
        assert usage == [('unreported',)]
        assert 'test@example.com' not in provider.calls[0] and '0901234567' not in provider.calls[0]
        if mode == 'private':
            assert chunks[0][0] is None and chunks[0][1]
    else:
        assert not chunks
        expected = {'missing_key': 'KNOWLEDGE_KEY_UNAVAILABLE',
                    'unknown_key': 'KNOWLEDGE_KEY_UNAVAILABLE',
                    'dimension': 'KNOWLEDGE_EMBEDDING_CONFIG_MISMATCH',
                    'model': 'KNOWLEDGE_EMBEDDING_CONFIG_MISMATCH',
                    'budget': 'AI_BUDGET_UNAVAILABLE'}
        if mode in expected:
            assert (state, code) == ('FAILED', expected[mode])
        elif mode == 'withdrawn':
            assert state == 'SUCCEEDED'
        else:
            assert state == 'RUNNING'


@pytest.mark.integration
def test_transient_retry_is_bounded(database):
    doc, settings = setup_job(database, 'safe text')

    class FailingProvider:
        def embed(self, texts, config):
            raise TransientProviderError('AI_TIMEOUT')

    worker = Ingestion(database, settings, Pricing.load('config/pricing.example.json'), 'worker',
                       FailingProvider())
    for attempt in range(1, 4):
        job = worker.claim()
        assert job['attempts'] == attempt
        worker.process(job)
        with database.connection() as conn:
            state, code = conn.execute('SELECT state,error_code FROM ingestion_jobs WHERE id=%s',
                                       (job['id'],)).fetchone()
            assert (state, code) == ('DEAD' if attempt == 3 else 'QUEUED', 'AI_TIMEOUT')
            conn.execute('UPDATE ingestion_jobs SET next_attempt_at=now() WHERE id=%s',
                         (job['id'],))
    with database.connection() as conn:
        assert conn.execute('SELECT count(*) FROM ai_usage_events WHERE ingestion_job_id=%s '
                            "AND state='unreported'", (job['id'],)).fetchone()[0] == 3
        assert conn.execute('SELECT index_status FROM knowledge_document_versions '
                            'WHERE document_id=%s', (doc,)).fetchone()[0] == 'FAILED'
