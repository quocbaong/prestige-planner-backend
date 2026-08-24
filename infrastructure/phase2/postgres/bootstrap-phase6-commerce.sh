#!/bin/sh
set -eu
/bootstrap/bootstrap-core-databases.sh
export PGUSER="${POSTGRES_USER:-core_owner}"
export PGPASSWORD="${POSTGRES_PASSWORD:-local-core-only}"
export PGDATABASE="${POSTGRES_DB:-postgres}"
psql -v ON_ERROR_STOP=1 -c "SELECT format('CREATE ROLE ticket_owner LOGIN PASSWORD %L', 'local-ticket-only') WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'ticket_owner')" | grep -q CREATE || true
psql -v ON_ERROR_STOP=1 -c "SELECT 'CREATE DATABASE order_db OWNER order_owner' WHERE NOT EXISTS (SELECT 1 FROM pg_database WHERE datname = 'order_db') \gexec"
psql -v ON_ERROR_STOP=1 -c "SELECT 'CREATE DATABASE ticket_db OWNER ticket_owner' WHERE NOT EXISTS (SELECT 1 FROM pg_database WHERE datname = 'ticket_db') \gexec"
psql -v ON_ERROR_STOP=1 -d ticket_db -c "ALTER SCHEMA public OWNER TO ticket_owner; GRANT USAGE, CREATE ON SCHEMA public TO ticket_owner;"
psql -v ON_ERROR_STOP=1 -d order_db -c "ALTER SCHEMA public OWNER TO order_owner; GRANT USAGE, CREATE ON SCHEMA public TO order_owner; CREATE EXTENSION IF NOT EXISTS pgcrypto;"
