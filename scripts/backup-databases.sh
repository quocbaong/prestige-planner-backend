#!/bin/sh
set -eu

backup_dir="${1:-./backups}"
timestamp="$(date -u +%Y%m%dT%H%M%SZ)"
mkdir -p "$backup_dir"

docker compose --profile all exec -T core-postgres \
  pg_dumpall --clean --if-exists -U core_owner | gzip > "$backup_dir/core-$timestamp.sql.gz"
docker compose --profile all exec -T payment-postgres \
  pg_dump --clean --if-exists -U payment_owner payment_db | gzip > "$backup_dir/payment-$timestamp.sql.gz"

echo "Database backups written to $backup_dir"
