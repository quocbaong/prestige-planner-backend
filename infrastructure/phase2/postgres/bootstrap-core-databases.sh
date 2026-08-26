#!/bin/sh
set -eu

export PGUSER="${POSTGRES_USER:-core_owner}"
export PGPASSWORD="${POSTGRES_PASSWORD:-local-core-only}"
export PGDATABASE="${POSTGRES_DB:-postgres}"

psql -v ON_ERROR_STOP=1 \
  -v legacy_password="${LEGACY_DB_PASSWORD:-local-legacy-only}" \
  -v auth_password="${AUTH_DB_PASSWORD:-local-auth-only}" \
  -v user_password="${USER_DB_PASSWORD:-local-user-only}" \
  -v notification_password="${NOTIFICATION_DB_PASSWORD:-local-notification-only}" \
  -v order_password="${ORDER_DB_PASSWORD:-local-order-only}" \
  -v event_password="${EVENT_DB_PASSWORD:-local-event-only}" <<'SQL'
SELECT format('CREATE ROLE legacy_owner LOGIN PASSWORD %L', :'legacy_password') WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'legacy_owner') \gexec
SELECT format('ALTER ROLE legacy_owner PASSWORD %L', :'legacy_password') \gexec
SELECT format('CREATE ROLE auth_owner LOGIN PASSWORD %L', :'auth_password') WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'auth_owner') \gexec
SELECT format('ALTER ROLE auth_owner PASSWORD %L', :'auth_password') \gexec
SELECT format('CREATE ROLE user_owner LOGIN PASSWORD %L', :'user_password') WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'user_owner') \gexec
SELECT format('ALTER ROLE user_owner PASSWORD %L', :'user_password') \gexec
SELECT format('CREATE ROLE notification_owner LOGIN PASSWORD %L', :'notification_password') WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'notification_owner') \gexec
SELECT format('ALTER ROLE notification_owner PASSWORD %L', :'notification_password') \gexec
SELECT format('CREATE ROLE order_owner LOGIN PASSWORD %L', :'order_password') WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'order_owner') \gexec
SELECT format('ALTER ROLE order_owner PASSWORD %L', :'order_password') \gexec
SELECT format('CREATE ROLE event_owner LOGIN PASSWORD %L', :'event_password') WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'event_owner') \gexec
SELECT format('ALTER ROLE event_owner PASSWORD %L', :'event_password') \gexec
SELECT 'CREATE DATABASE legacydb OWNER legacy_owner' WHERE NOT EXISTS (SELECT 1 FROM pg_database WHERE datname = 'legacydb') \gexec
SELECT 'CREATE DATABASE orderdb OWNER order_owner' WHERE NOT EXISTS (SELECT 1 FROM pg_database WHERE datname = 'orderdb') \gexec
SELECT 'CREATE DATABASE auth_db OWNER auth_owner' WHERE NOT EXISTS (SELECT 1 FROM pg_database WHERE datname = 'auth_db') \gexec
SELECT 'CREATE DATABASE user_db OWNER user_owner' WHERE NOT EXISTS (SELECT 1 FROM pg_database WHERE datname = 'user_db') \gexec
SELECT 'CREATE DATABASE event_db OWNER event_owner' WHERE NOT EXISTS (SELECT 1 FROM pg_database WHERE datname = 'event_db') \gexec
SELECT 'CREATE DATABASE notification_db OWNER notification_owner' WHERE NOT EXISTS (SELECT 1 FROM pg_database WHERE datname = 'notification_db') \gexec
REVOKE CONNECT ON DATABASE legacydb FROM PUBLIC; REVOKE CONNECT ON DATABASE orderdb FROM PUBLIC; REVOKE CONNECT ON DATABASE auth_db FROM PUBLIC; REVOKE CONNECT ON DATABASE user_db FROM PUBLIC; REVOKE CONNECT ON DATABASE event_db FROM PUBLIC; REVOKE CONNECT ON DATABASE notification_db FROM PUBLIC;
GRANT CONNECT ON DATABASE legacydb TO legacy_owner; GRANT CONNECT ON DATABASE orderdb TO order_owner; GRANT CONNECT ON DATABASE auth_db TO auth_owner; GRANT CONNECT ON DATABASE user_db TO user_owner; GRANT CONNECT ON DATABASE event_db TO event_owner; GRANT CONNECT ON DATABASE notification_db TO notification_owner;
SQL
psql -v ON_ERROR_STOP=1 -d auth_db <<'SQL'
ALTER SCHEMA public OWNER TO auth_owner;
GRANT USAGE, CREATE ON SCHEMA public TO auth_owner;
SQL

psql -v ON_ERROR_STOP=1 -d user_db <<'SQL'
ALTER SCHEMA public OWNER TO user_owner;
GRANT USAGE, CREATE ON SCHEMA public TO user_owner;
SQL

psql -v ON_ERROR_STOP=1 -d legacydb <<'SQL'
ALTER SCHEMA public OWNER TO legacy_owner;
GRANT USAGE, CREATE ON SCHEMA public TO legacy_owner;
SQL

psql -v ON_ERROR_STOP=1 -d event_db <<'SQL'
ALTER SCHEMA public OWNER TO event_owner;
GRANT USAGE, CREATE ON SCHEMA public TO event_owner;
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

psql -v ON_ERROR_STOP=1 -d notification_db <<'SQL'
ALTER SCHEMA public OWNER TO notification_owner;
GRANT USAGE, CREATE ON SCHEMA public TO notification_owner;
SQL

echo 'PASS: legacydb, auth_db, user_db and orderdb are ready with isolated owners'
