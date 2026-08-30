#!/bin/sh
set -eu

if [ "${CONFIRM_RESTORE:-}" != "RESTORE_PRESTIGE_DATABASES" ]; then
  echo "Restore refused. Set CONFIRM_RESTORE=RESTORE_PRESTIGE_DATABASES after verifying the target server." >&2
  exit 2
fi
if [ "$#" -ne 2 ]; then
  echo "Usage: $0 <core.sql.gz> <payment.sql.gz>" >&2
  exit 2
fi

gzip -dc "$1" | docker compose --profile all exec -T core-postgres psql -v ON_ERROR_STOP=1 -U core_owner -d postgres
gzip -dc "$2" | docker compose --profile all exec -T payment-postgres psql -v ON_ERROR_STOP=1 -U payment_owner -d payment_db

echo "Database restore completed"
