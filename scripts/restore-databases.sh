#!/bin/sh
set -eu

if [ "${CONFIRM_RESTORE:-}" != "RESTORE_PRESTIGE_DATABASES" ]; then
  echo "Restore refused. Set CONFIRM_RESTORE=RESTORE_PRESTIGE_DATABASES after verifying the target server." >&2
  exit 2
fi
usage="Usage: $0 <core.sql.gz> <payment.sql.gz> <ai.sql.gz> <minio.tar.gz>"
if [ "$#" -ne 4 ]; then
  echo "$usage" >&2
  exit 2
fi
for file in "$@"; do
  if [ ! -f "$file" ] || [ ! -r "$file" ]; then
    echo "Restore refused: cannot read $file" >&2
    echo "$usage" >&2
    exit 2
  fi
done

compose="docker compose --profile all"
databases="core-postgres payment-postgres ai-postgres"

# Nothing may hold a connection while databases are dropped, and MinIO must be idle.
others=""
for service in $($compose config --services); do
  case " $databases " in *" $service "*) ;; *) others="$others $service" ;; esac
done
# shellcheck disable=SC2086
$compose stop $others
# shellcheck disable=SC2086
$compose start $databases
for service in $databases; do
  tries=0
  until $compose exec -T "$service" sh -c 'pg_isready -q -U "$POSTGRES_USER" -d postgres'; do
    tries=$((tries + 1))
    if [ "$tries" -ge 60 ]; then
      echo "Restore failed: $service is not ready" >&2
      exit 1
    fi
    sleep 1
  done
done

# The dump drops and recreates every role, including the superuser this session runs as.
# PostgreSQL 16.16 stamps a pg_attver option on every new column, and servers older than
# 16.16 refuse to set it; it holds no data, so those statements are skipped.
core_user="$($compose exec -T core-postgres sh -c 'printf %s "$POSTGRES_USER"')"
gzip -dc "$1" \
  | sed -e "/^DROP ROLE IF EXISTS $core_user;\$/d" -e "/^CREATE ROLE $core_user;\$/d" \
        -e '/^ALTER TABLE ONLY .* ALTER COLUMN .* SET (pg_attver=[0-9]*);$/d' \
  | $compose exec -T core-postgres psql -v ON_ERROR_STOP=1 -U "$core_user" -d postgres
gzip -dc "$2" | $compose exec -T payment-postgres psql -v ON_ERROR_STOP=1 -U payment_owner -d payment_db
gzip -dc "$3" | $compose exec -T ai-postgres sh -c 'psql -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB"'

minio_id="$($compose ps -aq minio)"
if [ -z "$minio_id" ]; then
  echo "Restore failed: no minio container exists; create the stack first." >&2
  exit 1
fi
docker run --rm -i --volumes-from "$minio_id" alpine:3.20 \
  sh -c 'find /data -mindepth 1 -delete && tar -xzf - -C /data' < "$4"

echo "Restore completed. Start the stack with the usual command for this environment."
echo "AI_KNOWLEDGE_ENCRYPTION_KEY and the database passwords in .env must be the ones in use when the backup was taken."
