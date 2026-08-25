#!/bin/sh
set -eu

export PGUSER="${POSTGRES_USER:-payment_owner}"
export PGPASSWORD="${POSTGRES_PASSWORD:-local-payment-only}"
export PGDATABASE="postgres"

psql -v ON_ERROR_STOP=1 <<'SQL'
SELECT 'CREATE DATABASE payment_db OWNER payment_owner'
WHERE NOT EXISTS (SELECT 1 FROM pg_database WHERE datname = 'payment_db') \gexec
REVOKE CONNECT ON DATABASE payment_db FROM PUBLIC;
GRANT CONNECT ON DATABASE payment_db TO payment_owner;
SQL

psql -v ON_ERROR_STOP=1 -d payment_db <<'SQL'
ALTER SCHEMA public OWNER TO payment_owner;
GRANT USAGE, CREATE ON SCHEMA public TO payment_owner;
SQL

echo 'PASS: payment_db is ready with isolated owner'
