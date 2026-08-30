# Backup, PITR and restore verification

Core and Payment RDS instances use encrypted automated backups with 35-day retention, continuous transaction logs (PITR), deletion protection, and a final snapshot requirement. Production additionally exports PostgreSQL logs to the centralized logging account and copies approved snapshots to a separate backup account/region according to the platform retention policy.

Minimum restore verification, performed at least monthly and before production infrastructure changes:

```powershell
aws rds restore-db-instance-to-point-in-time `
  --source-db-instance-identifier prestige-core-primary `
  --target-db-instance-identifier prestige-core-restore-verification `
  --restore-time (Get-Date).ToUniversalTime().AddMinutes(-10).ToString('o')
aws rds wait db-instance-available --db-instance-identifier prestige-core-restore-verification
psql "$env:RESTORE_CORE_JDBC_URL" -c "select count(*) from outbox_event; select now();"
aws rds delete-db-instance --db-instance-identifier prestige-core-restore-verification --skip-final-snapshot
```

Repeat for Payment, record the restore timestamp, checksum/count evidence, RTO and RPO in the change ticket, and remove the temporary instance. The verification must confirm schema migrations, a known sentinel row, and that no production application points at the restored instance.
