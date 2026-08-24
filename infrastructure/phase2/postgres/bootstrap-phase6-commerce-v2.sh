#!/bin/sh
set -eu
/bootstrap/bootstrap-core-databases.sh
export PGUSER="${POSTGRES_USER:-core_owner}"
export PGPASSWORD="${POSTGRES_PASSWORD:-local-core-only}"
export TICKET_DB_PASSWORD="${TICKET_DB_PASSWORD:-local-ticket-only}"
export PGDATABASE="${POSTGRES_DB:-postgres}"
psql -v ON_ERROR_STOP=1 -v ticket_password="$TICKET_DB_PASSWORD" <<'SQL'
SELECT format('CREATE ROLE ticket_owner LOGIN PASSWORD %L', :'ticket_password') WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'ticket_owner') \gexec
SELECT format('ALTER ROLE ticket_owner PASSWORD %L', :'ticket_password') \gexec
SELECT 'CREATE DATABASE order_db OWNER order_owner' WHERE NOT EXISTS (SELECT 1 FROM pg_database WHERE datname = 'order_db') \gexec
SELECT 'CREATE DATABASE ticket_db OWNER ticket_owner' WHERE NOT EXISTS (SELECT 1 FROM pg_database WHERE datname = 'ticket_db') \gexec
SQL
psql -v ON_ERROR_STOP=1 -d ticket_db -c "REVOKE CONNECT ON DATABASE ticket_db FROM PUBLIC; GRANT CONNECT ON DATABASE ticket_db TO ticket_owner; ALTER SCHEMA public OWNER TO ticket_owner; GRANT USAGE, CREATE ON SCHEMA public TO ticket_owner;"
psql -v ON_ERROR_STOP=1 -d order_db -c "REVOKE CONNECT ON DATABASE order_db FROM PUBLIC; GRANT CONNECT ON DATABASE order_db TO order_owner; ALTER SCHEMA public OWNER TO order_owner; GRANT USAGE, CREATE ON SCHEMA public TO order_owner; CREATE EXTENSION IF NOT EXISTS pgcrypto;"
