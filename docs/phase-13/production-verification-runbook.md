# Phase 13 production evidence runbook

This runbook produces evidence; it does not authorize a cutover, data mutation,
credential revocation, or resource deletion. Run it from the approved deployment
environment. Store command output in the change/audit system, not in Git, and never
capture secret values.

## Required identifiers

Record the production release/change identifier, deployed Gateway image digest,
service image digests, infrastructure workspace/account/region, backup identifiers,
PITR markers, restore-verification identifier, canary window, rollback decision owner,
and rollback deadline. Database URLs and credentials are inputs but must never be
written to an evidence file.

## Preflight and infrastructure

```powershell
./infrastructure/production/verify-prod-config.ps1
terraform -chdir=infrastructure/production show -json <approved-state-or-plan> |
  Set-Content -LiteralPath <secure-audit-location>/terraform-show.json
aws elbv2 describe-target-health --target-group-arn <gateway-target-group-arn>
aws rds describe-db-instances --db-instance-identifier <core-primary-id>
aws rds describe-db-instances --db-instance-identifier <payment-primary-id>
aws kafka describe-cluster-v2 --cluster-arn <kafka-cluster-arn>
aws elasticache describe-replication-groups --replication-group-id <redis-group-id>
aws s3api head-bucket --bucket <media-bucket-id>
```

The reviewer must verify HTTPS and at least two healthy Gateway targets; private
service networking; Core and Payment primary, Multi-AZ standby and read replica;
separate read/write endpoints; Kafka replication/ISR; Redis HA; object storage;
secret-store references; backup/PITR; and replication/Kafka/DLQ alerts. Terraform
source or local Compose output alone is not production evidence.

## Backup and restore evidence

Record the final pre-retirement snapshot identifiers, creation timestamps, exported
manifest/checksum, PITR markers and last isolated restore-verification result. Follow
`infrastructure/production/backup-policy.md` and
`infrastructure/production/failover-restore-runbook.md`. Do not delete the isolated
restore until counts, checksums, sentinel rows, RTO and RPO have been reviewed.

## Read-only reconciliation

Supply the eight production-like connection URLs through the approved secret
injection mechanism, then run:

```powershell
./infrastructure/phase13/phase13-reconcile-readonly.ps1 `
  -OutputPath <secure-audit-location>/phase13-reconciliation.json
```

Every query runs in a read-only transaction. A non-zero exit, missing source, null,
duplicate, orphan, UUID/natural-key mismatch, timezone anomaly, count/checksum
mismatch or missing ownership checkpoint blocks retirement. Never use this script to
backfill or repair data.

## Canary and soak

Use the migration SLO and approved observation duration from the change ticket. At
the beginning and end, capture Gateway route inventory and deployed configuration.
Throughout the window capture Gateway/service health, request/error rate and p95/p99
latency, Kafka consumer lag/ISR/DLQ, database replication lag, and Outbox
pending/retry/failure. Query access logs and database audit telemetry for zero traffic
to the legacy hostname/port and zero writes by the legacy database principal.

Stop and invoke the rollback decision owner if an SLO or invariant fails. After a new
service has written its own database, do not simply point the route back to the
monolith. Freeze both writers, drain or safely terminate in-flight callbacks, reconcile
the checkpoint window, replay idempotent Outbox/Kafka records, apply the documented
forward-fix or reverse-sync plan, and only then execute the approved route decision.

## Approval record

Gate B requires all Gate A rows to be PASS, links to immutable evidence, an explicit
rollback deadline, and user/change-authority approval of the exact removal inventory
in `retirement-readiness.json`. Credential/network retirement and any later schema
cleanup require their own authority. Schema/table/data deletion is outside the
writer-switch deployment and must wait for the observation window.
