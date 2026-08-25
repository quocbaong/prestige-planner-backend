# Phase 7 — Payment/Finance extraction hand-off

## Scope completed

Payment Service owns the existing `transactions`, `withdrawal_requests`,
`OrganizerProfile.total_revenue/available_balance` projection, Payment settings,
mock authorizations, and finance transaction/withdrawal/report read models in a
separate PostgreSQL database named `payment_db`. Flyway uses the independent
`payment_flyway_schema_history` table.

All cross-domain values are UUID references or copied display snapshots. There
are no Payment connections, entities, repositories, or foreign keys for
`order_db`, `ticket_db`, or `user_db`. Order calls the internal Payment Provider
contract by REST; Payment does not own Order/Ticket lifecycle.

## Compatibility

The contract is `contracts/openapi/payment-service.yaml` and retains:

- `POST /api/v1/internal/payments/authorize` → `MOCK-xxxxxxxx`, `PENDING`, the
  existing mock URL and message;
- organizer finance overview, transaction list, withdrawal create/list, and
  financial export paths; `format=excel` remains XLSX and `format=pdf` remains
  PDF;
- Payment-owned dashboard revenue/finance reads and admin finance reads;
- Payment-owned settings GET/POST for the four Payment keys.

The Gateway flag `ROUTE_PAYMENT_FINANCE_ENABLED` is false by default. Enable it
only after the operator backfill, manifest verification, and smoke tests. Turn
it off to roll back to the legacy facade. Primary is the only Payment read/write
endpoint; no read replica is used for consistency-sensitive operations.

## Backfill and reconciliation

Run `phase7-payment-backfill.ps1` with separate legacy and Payment PostgreSQL
connection strings. It is a dry run unless `-Apply -Confirm` is supplied. The
operator computes the existing formula:

`total_revenue = SUM(registrations.final_amount WHERE CONFIRMED)`

`net_revenue = total_revenue - SUCCESS PLATFORM_FEE - SUCCESS REFUND`

`available_balance = net_revenue - PENDING/PROCESSING withdrawals`

The source profile values are retained as `source_*` evidence, while the new
projection is calculated. Counts, canonical SHA-256 checksums for transactions,
withdrawals, balances and Payment-owned settings, amount totals,
`payment_migration_checkpoints`, and `payment_reconciliation_manifest` are
required before cutover. A count, checksum, or amount-total mismatch stops the
script and leaves the checkpoint non-matching; `MATCH` evidence is written only
after destination verification.

Settings are copied only for `finance.currency`, `finance.commissionRate`,
`finance.subscriptionPlan`, and `api.stripeActive`. The ownership inventory
records Notification for `api.sendGridActive`, Auth for `security.*`, and User
for `branding.*`; no Payment shared-settings table is used and no key is
unowned.

## Tests and known debt

Payment context, mock result, report artifacts, write-freeze, identity boundary,
schema isolation, and Gateway route rollback tests pass. The PostgreSQL
integration test is Docker-gated and is skipped when Docker is unavailable; the
operator backfill still requires the supplied legacy and Payment PostgreSQL
connections and is intentionally not fabricated here.

Technical debt intentionally retained: mock/sandbox provider only; balance is a
projection and not a ledger; no real payment, webhook, refund workflow, escrow,
payout, or business reconciliation. No new webhook/refund/reconciliation
states were introduced. Stop at Phase 7.
