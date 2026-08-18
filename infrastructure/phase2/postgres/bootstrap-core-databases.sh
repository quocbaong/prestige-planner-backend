#!/bin/sh
set -eu

export PGUSER="${POSTGRES_USER:-core_owner}"
export PGPASSWORD="${POSTGRES_PASSWORD:-local-core-only}"
export PGDATABASE="${POSTGRES_DB:-postgres}"

psql -v ON_ERROR_STOP=1 \
  -v legacy_password="${LEGACY_DB_PASSWORD:-local-legacy-only}" \
  -v order_password="${ORDER_DB_PASSWORD:-local-order-only}" <<'SQL'
SELECT format('CREATE ROLE legacy_owner LOGIN PASSWORD %L', :'legacy_password')
WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'legacy_owner') \gexec
SELECT format('ALTER ROLE legacy_owner PASSWORD %L', :'legacy_password') \gexec

SELECT format('CREATE ROLE order_owner LOGIN PASSWORD %L', :'order_password')
WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'order_owner') \gexec
SELECT format('ALTER ROLE order_owner PASSWORD %L', :'order_password') \gexec

SELECT 'CREATE DATABASE legacydb OWNER legacy_owner'
WHERE NOT EXISTS (SELECT 1 FROM pg_database WHERE datname = 'legacydb') \gexec
SELECT 'CREATE DATABASE orderdb OWNER order_owner'
WHERE NOT EXISTS (SELECT 1 FROM pg_database WHERE datname = 'orderdb') \gexec

REVOKE CONNECT ON DATABASE legacydb FROM PUBLIC;
REVOKE CONNECT ON DATABASE orderdb FROM PUBLIC;
GRANT CONNECT ON DATABASE legacydb TO legacy_owner;
GRANT CONNECT ON DATABASE orderdb TO order_owner;
SQL

psql -v ON_ERROR_STOP=1 -d legacydb <<'SQL'
ALTER SCHEMA public OWNER TO legacy_owner;
GRANT USAGE, CREATE ON SCHEMA public TO legacy_owner;
SQL

psql -v ON_ERROR_STOP=1 -d orderdb <<'SQL'
ALTER SCHEMA public OWNER TO order_owner;
GRANT USAGE, CREATE ON SCHEMA public TO order_owner;
CREATE EXTENSION IF NOT EXISTS pgcrypto;

CREATE TABLE IF NOT EXISTS sample_order (
    id UUID PRIMARY KEY,
    description TEXT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE IF NOT EXISTS outbox_event (
    event_id UUID PRIMARY KEY,
    topic TEXT NOT NULL,
    event_key TEXT NOT NULL,
    event_type TEXT NOT NULL,
    correlation_id TEXT NOT NULL,
    traceparent TEXT,
    payload JSONB NOT NULL,
    occurred_at TIMESTAMPTZ NOT NULL,
    published_at TIMESTAMPTZ,
    attempts INTEGER NOT NULL DEFAULT 0,
    last_error TEXT
);
CREATE INDEX IF NOT EXISTS idx_outbox_unpublished
    ON outbox_event (published_at, occurred_at) WHERE published_at IS NULL;

CREATE TABLE IF NOT EXISTS inbox_event (
    event_id UUID PRIMARY KEY,
    event_type TEXT NOT NULL,
    correlation_id TEXT NOT NULL,
    delivery_count INTEGER NOT NULL DEFAULT 1,
    received_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
ALTER TABLE inbox_event ADD COLUMN IF NOT EXISTS delivery_count INTEGER NOT NULL DEFAULT 1;

CREATE TABLE IF NOT EXISTS sample_order_side_effect (
    id BIGSERIAL PRIMARY KEY,
    source_event_id UUID NOT NULL UNIQUE REFERENCES inbox_event(event_id),
    order_id UUID NOT NULL,
    effect TEXT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

ALTER TABLE sample_order OWNER TO order_owner;
ALTER TABLE outbox_event OWNER TO order_owner;
ALTER TABLE inbox_event OWNER TO order_owner;
ALTER TABLE sample_order_side_effect OWNER TO order_owner;
GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA public TO order_owner;
SQL

echo 'PASS: legacydb and orderdb are ready with isolated owners'
