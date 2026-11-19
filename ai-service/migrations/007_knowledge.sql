CREATE EXTENSION IF NOT EXISTS vector WITH SCHEMA public;
CREATE EXTENSION IF NOT EXISTS pg_trgm WITH SCHEMA public;
CREATE EXTENSION IF NOT EXISTS unaccent WITH SCHEMA public;

CREATE FUNCTION ai_unaccent(value text) RETURNS text
LANGUAGE sql IMMUTABLE STRICT PARALLEL SAFE AS $$
    SELECT translate(public.unaccent('public.unaccent'::regdictionary, value), 'đĐ', 'dd')
$$;

CREATE TABLE knowledge_documents (
    id UUID PRIMARY KEY,
    scope TEXT NOT NULL CHECK (scope IN ('PLATFORM_PUBLIC', 'EVENT_PUBLIC', 'EVENT_OWNER_ONLY')),
    event_id UUID,
    source_type TEXT NOT NULL CHECK (source_type IN
        ('PLATFORM_FAQ', 'EVENT_FAQ', 'EVENT_POLICY', 'EVENT_CONTENT')),
    owner_ref TEXT,
    version BIGINT NOT NULL DEFAULT 0 CHECK (version >= 0),
    active_version INTEGER,
    deleted_at TIMESTAMPTZ,
    created_by TEXT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CHECK ((scope = 'PLATFORM_PUBLIC') = (event_id IS NULL)),
    UNIQUE (id, scope)
);
CREATE INDEX knowledge_documents_acl_idx ON knowledge_documents (scope, event_id, id)
    WHERE deleted_at IS NULL;

CREATE TABLE knowledge_document_versions (
    document_id UUID NOT NULL,
    document_version INTEGER NOT NULL CHECK (document_version > 0),
    scope TEXT NOT NULL,
    title TEXT NOT NULL,
    text TEXT,
    text_ciphertext BYTEA,
    text_key_id BYTEA,
    locale TEXT NOT NULL,
    checksum TEXT NOT NULL,
    approval_status TEXT NOT NULL CHECK (approval_status IN
        ('DRAFT', 'PENDING_REVIEW', 'APPROVED', 'REJECTED', 'WITHDRAWN')),
    index_status TEXT NOT NULL CHECK (index_status IN
        ('NOT_INDEXED', 'QUEUED', 'PROCESSING', 'READY', 'FAILED')),
    effective_from TIMESTAMPTZ,
    effective_to TIMESTAMPTZ,
    review_reason TEXT,
    submitted_by TEXT,
    reviewed_by TEXT,
    approval_exemption BOOLEAN NOT NULL DEFAULT FALSE,
    withdrawn_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (document_id, document_version),
    UNIQUE (document_id, document_version, scope),
    FOREIGN KEY (document_id, scope) REFERENCES knowledge_documents (id, scope),
    CHECK (effective_from IS NULL OR effective_to IS NULL OR effective_from < effective_to),
    CHECK ((scope = 'EVENT_OWNER_ONLY' AND text IS NULL AND text_ciphertext IS NOT NULL
            AND text_key_id IS NOT NULL) OR
           (scope IN ('PLATFORM_PUBLIC', 'EVENT_PUBLIC') AND text IS NOT NULL
            AND text_ciphertext IS NULL AND text_key_id IS NULL))
);
ALTER TABLE knowledge_documents ADD FOREIGN KEY (id, active_version)
    REFERENCES knowledge_document_versions (document_id, document_version);

CREATE TABLE knowledge_chunks (
    id UUID PRIMARY KEY,
    document_id UUID NOT NULL,
    document_version INTEGER NOT NULL,
    scope TEXT NOT NULL,
    chunk_index INTEGER NOT NULL CHECK (chunk_index >= 0),
    content TEXT,
    content_ciphertext BYTEA,
    content_key_id BYTEA,
    content_normalized TEXT GENERATED ALWAYS AS (ai_unaccent(lower(content))) STORED,
    token_estimate INTEGER NOT NULL CHECK (token_estimate >= 0),
    embedding public.vector(768),
    embedding_provider TEXT NOT NULL,
    embedding_model TEXT NOT NULL,
    embedding_dim INTEGER NOT NULL CHECK (embedding_dim = 768),
    embedding_version TEXT NOT NULL,
    UNIQUE (document_id, document_version, chunk_index),
    FOREIGN KEY (document_id, document_version, scope)
        REFERENCES knowledge_document_versions (document_id, document_version, scope),
    CHECK ((scope = 'EVENT_OWNER_ONLY' AND content IS NULL AND content_ciphertext IS NOT NULL
            AND content_key_id IS NOT NULL) OR
           (scope IN ('PLATFORM_PUBLIC', 'EVENT_PUBLIC') AND content IS NOT NULL
            AND content_ciphertext IS NULL AND content_key_id IS NULL))
);
CREATE INDEX knowledge_chunks_embedding_idx ON knowledge_chunks
    USING hnsw (embedding public.vector_cosine_ops);
CREATE INDEX knowledge_chunks_normalized_idx ON knowledge_chunks
    USING gin (content_normalized public.gin_trgm_ops) WHERE content IS NOT NULL;
CREATE INDEX knowledge_chunks_version_idx ON knowledge_chunks (document_id, document_version);

CREATE TABLE ingestion_jobs (
    id UUID PRIMARY KEY,
    document_id UUID NOT NULL,
    document_version INTEGER NOT NULL,
    action TEXT NOT NULL CHECK (action IN ('INDEX', 'PURGE')),
    embedding_version TEXT NOT NULL,
    state TEXT NOT NULL CHECK (state IN ('QUEUED', 'RUNNING', 'SUCCEEDED', 'FAILED', 'DEAD')),
    lease_owner TEXT,
    lease_until TIMESTAMPTZ,
    fencing_token BIGINT NOT NULL DEFAULT 0,
    attempts INTEGER NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    error_code TEXT,
    version BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    FOREIGN KEY (document_id, document_version)
        REFERENCES knowledge_document_versions (document_id, document_version),
    UNIQUE (document_id, document_version, embedding_version, action)
);
CREATE INDEX ingestion_jobs_due_idx ON ingestion_jobs (state, next_attempt_at);
CREATE TABLE knowledge_audit (
    id UUID PRIMARY KEY,
    document_id UUID NOT NULL,
    document_version INTEGER NOT NULL,
    action TEXT NOT NULL,
    actor_ref TEXT NOT NULL,
    detail JSONB NOT NULL DEFAULT '{}'::jsonb,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    FOREIGN KEY (document_id, document_version)
        REFERENCES knowledge_document_versions (document_id, document_version)
);
CREATE TABLE ai_citations (
    id UUID PRIMARY KEY,
    run_id UUID NOT NULL REFERENCES ai_runs(id),
    chunk_id UUID REFERENCES knowledge_chunks(id) ON DELETE SET NULL,
    document_id UUID NOT NULL,
    document_version INTEGER NOT NULL,
    title TEXT NOT NULL,
    source_type TEXT NOT NULL,
    scope TEXT NOT NULL,
    event_id UUID,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    FOREIGN KEY (document_id, document_version)
        REFERENCES knowledge_document_versions (document_id, document_version)
);
CREATE INDEX ai_citations_run_idx ON ai_citations (run_id);
CREATE TABLE knowledge_invalidation_outbox (
    event_id UUID PRIMARY KEY,
    refs JSONB NOT NULL,
    reason TEXT NOT NULL,
    status TEXT NOT NULL,
    attempts INTEGER NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
ALTER TABLE ai_budget_reservations ALTER COLUMN run_id DROP NOT NULL;
ALTER TABLE ai_budget_reservations ADD COLUMN ingestion_job_id UUID REFERENCES ingestion_jobs(id);
ALTER TABLE ai_budget_reservations ADD CHECK (num_nonnulls(run_id, ingestion_job_id) = 1);
ALTER TABLE ai_usage_events ALTER COLUMN run_id DROP NOT NULL;
ALTER TABLE ai_usage_events ADD COLUMN ingestion_job_id UUID REFERENCES ingestion_jobs(id);
ALTER TABLE ai_usage_events ADD CHECK (num_nonnulls(run_id, ingestion_job_id) = 1);
