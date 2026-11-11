#!/bin/sh
# Run inside the existing core-postgres container, with CHAT_DB_PASSWORD supplied.
set -eu
: "${CHAT_DB_PASSWORD:?Set CHAT_DB_PASSWORD before running this script}"
export PGUSER="${POSTGRES_USER:-core_owner}"
export PGPASSWORD="${POSTGRES_PASSWORD:?POSTGRES_PASSWORD is required}"
export PGDATABASE="${POSTGRES_DB:-postgres}"
psql -v ON_ERROR_STOP=1 -v chat_password="$CHAT_DB_PASSWORD" <<'SQL'
SELECT format('CREATE ROLE chat_owner LOGIN PASSWORD %L', :'chat_password') WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'chat_owner') \gexec
SELECT 'CREATE DATABASE chat_db OWNER chat_owner' WHERE NOT EXISTS (SELECT 1 FROM pg_database WHERE datname = 'chat_db') \gexec
SQL
psql -v ON_ERROR_STOP=1 -d chat_db -c 'REVOKE CONNECT ON DATABASE chat_db FROM PUBLIC; GRANT CONNECT ON DATABASE chat_db TO chat_owner; ALTER SCHEMA public OWNER TO chat_owner; GRANT USAGE, CREATE ON SCHEMA public TO chat_owner;'
