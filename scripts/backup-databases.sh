#!/bin/sh
set -eu
umask 077

backup_dir="${1:-./backups}"
timestamp="$(date -u +%Y%m%dT%H%M%SZ)"
mkdir -p "$backup_dir"

# save <file> <gzip|raw> <command...>
# POSIX sh has no pipefail, so a failing producer marks "<file>.failed" itself; the
# file only gets its final name when both the producer and the writer succeeded.
save() {
  file="$backup_dir/$1"; filter="$2"; shift 2
  rm -f "$file.partial" "$file.failed"
  if [ "$filter" = gzip ]; then
    { "$@" || : > "$file.failed"; } | gzip > "$file.partial" || : > "$file.failed"
  else
    { "$@" || : > "$file.failed"; } > "$file.partial" || : > "$file.failed"
  fi
  if [ -e "$file.failed" ]; then
    rm -f "$file.partial" "$file.failed"
    echo "Backup failed: $file" >&2
    exit 1
  fi
  mv "$file.partial" "$file"
  echo "  $file"
}

minio_id="$(docker compose --profile all ps -q minio)"
if [ -z "$minio_id" ]; then
  echo "Backup refused: the minio container is not running." >&2
  exit 1
fi

echo "Writing backups to $backup_dir:"
save "core-$timestamp.sql.gz" gzip docker compose --profile all exec -T core-postgres \
  pg_dumpall --clean --if-exists -U core_owner
save "payment-$timestamp.sql.gz" gzip docker compose --profile all exec -T payment-postgres \
  pg_dump --clean --if-exists -U payment_owner payment_db
save "ai-$timestamp.sql.gz" gzip docker compose --profile all exec -T ai-postgres \
  sh -c 'pg_dump --clean --if-exists -U "$POSTGRES_USER" "$POSTGRES_DB"'
save "minio-$timestamp.tar.gz" raw docker run --rm --volumes-from "$minio_id":ro alpine:3.20 \
  sh -c 'tar -czf - -C /data .'
