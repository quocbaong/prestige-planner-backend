#!/bin/sh
set -eu

export PGUSER="${POSTGRES_USER:-core_owner}"
export PGPASSWORD="${POSTGRES_PASSWORD:-local-core-only}"
export PGDATABASE="${POSTGRES_DB:-postgres}"

psql -v ON_ERROR_STOP=1 \
  -v auth_password="${AUTH_DB_PASSWORD:-local-auth-only}" \
  -v user_password="${USER_DB_PASSWORD:-local-user-only}" \
  -v event_password="${EVENT_DB_PASSWORD:-local-event-only}" \
  -v ticket_password="${TICKET_DB_PASSWORD:-local-ticket-only}" \
  -v order_password="${ORDER_DB_PASSWORD:-local-order-only}" \
  -v chat_password="${CHAT_DB_PASSWORD:-local-chat-only}" \
  -v notification_password="${NOTIFICATION_DB_PASSWORD:-local-notification-only}" <<'SQL'
SELECT format('CREATE ROLE auth_owner LOGIN PASSWORD %L', :'auth_password') WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'auth_owner') \gexec
SELECT format('ALTER ROLE auth_owner PASSWORD %L', :'auth_password') \gexec
SELECT format('CREATE ROLE user_owner LOGIN PASSWORD %L', :'user_password') WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'user_owner') \gexec
SELECT format('ALTER ROLE user_owner PASSWORD %L', :'user_password') \gexec
SELECT format('CREATE ROLE event_owner LOGIN PASSWORD %L', :'event_password') WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'event_owner') \gexec
SELECT format('ALTER ROLE event_owner PASSWORD %L', :'event_password') \gexec
SELECT format('CREATE ROLE ticket_owner LOGIN PASSWORD %L', :'ticket_password') WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'ticket_owner') \gexec
SELECT format('ALTER ROLE ticket_owner PASSWORD %L', :'ticket_password') \gexec
SELECT format('CREATE ROLE order_owner LOGIN PASSWORD %L', :'order_password') WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'order_owner') \gexec
SELECT format('ALTER ROLE order_owner PASSWORD %L', :'order_password') \gexec
SELECT format('CREATE ROLE chat_owner LOGIN PASSWORD %L', :'chat_password') WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'chat_owner') \gexec
SELECT format('ALTER ROLE chat_owner PASSWORD %L', :'chat_password') \gexec
SELECT format('CREATE ROLE notification_owner LOGIN PASSWORD %L', :'notification_password') WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'notification_owner') \gexec
SELECT format('ALTER ROLE notification_owner PASSWORD %L', :'notification_password') \gexec

SELECT 'CREATE DATABASE auth_db OWNER auth_owner' WHERE NOT EXISTS (SELECT 1 FROM pg_database WHERE datname = 'auth_db') \gexec
SELECT 'CREATE DATABASE user_db OWNER user_owner' WHERE NOT EXISTS (SELECT 1 FROM pg_database WHERE datname = 'user_db') \gexec
SELECT 'CREATE DATABASE event_db OWNER event_owner' WHERE NOT EXISTS (SELECT 1 FROM pg_database WHERE datname = 'event_db') \gexec
SELECT 'CREATE DATABASE ticket_db OWNER ticket_owner' WHERE NOT EXISTS (SELECT 1 FROM pg_database WHERE datname = 'ticket_db') \gexec
SELECT 'CREATE DATABASE order_db OWNER order_owner' WHERE NOT EXISTS (SELECT 1 FROM pg_database WHERE datname = 'order_db') \gexec
SELECT 'CREATE DATABASE chat_db OWNER chat_owner' WHERE NOT EXISTS (SELECT 1 FROM pg_database WHERE datname = 'chat_db') \gexec
SELECT 'CREATE DATABASE marketplace_db OWNER core_owner' WHERE NOT EXISTS (SELECT 1 FROM pg_database WHERE datname = 'marketplace_db') \gexec
SELECT 'CREATE DATABASE notification_db OWNER notification_owner' WHERE NOT EXISTS (SELECT 1 FROM pg_database WHERE datname = 'notification_db') \gexec
SQL

for database_owner in \
  auth_db:auth_owner \
  user_db:user_owner \
  event_db:event_owner \
  ticket_db:ticket_owner \
  order_db:order_owner \
  chat_db:chat_owner \
  marketplace_db:core_owner \
  notification_db:notification_owner
do
  database="${database_owner%%:*}"
  owner="${database_owner##*:}"
  psql -v ON_ERROR_STOP=1 -d "$database" -c "REVOKE CONNECT ON DATABASE $database FROM PUBLIC; GRANT CONNECT ON DATABASE $database TO $owner; ALTER SCHEMA public OWNER TO $owner; GRANT USAGE, CREATE ON SCHEMA public TO $owner;"
done

echo 'Core service databases are ready with isolated owners.'
