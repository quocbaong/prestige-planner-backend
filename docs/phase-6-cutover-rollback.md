# Phase 6 cutover / rollback runbook

## Runtime state

Phase 6 uses one explicit Gateway route per Ticket/Order path. The default
cutover state is:

- `LEGACY_TICKET_ORDER_WRITES_ENABLED=false`
- `TICKET_WRITES_ENABLED=true`
- `ORDER_WRITES_ENABLED=true`
- Phase 6 route flags enabled

The route-off state disables the explicit routes and leaves the legacy
`/api/v1/**` fallback available. `rollback-freeze` disables both new-service
writers and legacy commerce writers while the reverse-sync runs.

Apply a state only with the confirmation switch:

```powershell
./infrastructure/phase6/phase6-writer-freeze.ps1 -Mode cutover -Apply -Confirm
./infrastructure/phase6/phase6-writer-freeze.ps1 -Mode rollback-freeze -Apply -Confirm
./infrastructure/phase6/phase6-writer-freeze.ps1 -Mode re-cutover -Apply -Confirm
```

Every applied state writes evidence under `infrastructure/phase6/evidence/`.
The cutover baseline must reference the applied cutover evidence:

```powershell
./infrastructure/phase6/phase6-cutover-snapshot.ps1 `
  -DeltaFrom $delta `
  -ConfirmLegacyFrozen `
  -FreezeEvidenceFile ./infrastructure/phase6/evidence/phase6-writer-cutover.json
```

## Reverse-sync and rollback rehearsal

Rollback requires all writers frozen and uses the checkpoint window from the
baseline. Changed rows are upserted to Legacy; rows deleted from a destination
after the baseline are deleted from Legacy only when their baseline ID is
absent. Registration items are projected from Ticket rows because the Legacy
model has no `registration_items` table. The script is client-side `\copy`
based and does not grant service database credentials to another service.

```powershell
./infrastructure/phase6/phase6-rollback.ps1 `
  -DeltaFrom $delta `
  -BaselineManifest ./infrastructure/phase6/evidence/phase6-cutover-rehearsal-manifest.json `
  -FreezeEvidenceFile ./infrastructure/phase6/evidence/phase6-writer-rollback-freeze.json `
  -ConfirmReverseSync -DryRun

./infrastructure/phase6/phase6-rollback.ps1 `
  -DeltaFrom $delta `
  -BaselineManifest ./infrastructure/phase6/evidence/phase6-cutover-rehearsal-manifest.json `
  -FreezeEvidenceFile ./infrastructure/phase6/evidence/phase6-writer-rollback-freeze.json `
  -ConfirmReverseSync
```

Ticket and QR rows have rollback timestamps so status/check-in changes are
included in the delta. The reverse-sync script reconciles IDs line-by-line and
fails before applying deletion when a referenced registration would be lost.

## Evidence

The executed rehearsal is recorded in:

- `infrastructure/phase6/evidence/phase6-writer-cutover.json`
- `infrastructure/phase6/evidence/phase6-cutover-rehearsal-manifest.json`
- `infrastructure/phase6/evidence/phase6-writer-rollback-freeze.json`
- `infrastructure/phase6/evidence/phase6-rollback-rehearsal-updated-at.json`
- `infrastructure/phase6/evidence/phase6-rollback-reverse-sync-updated-at.json`
- `infrastructure/phase6/evidence/phase6-writer-re-cutover.json`

The rehearsal verified route-off with a Legacy response (`401` without an
attendee token), route-on with Ticket Service (`200` and ticket-type JSON),
reverse-sync success, and zero baseline-ID deletions. The post-rehearsal
checkpoint verification remained `MATCH` for all Phase 6 checkpoints; the final verification is `phase6-verify-after-rollback-updated-at.json`.

Static QR, no reservation TTL, mock payment, advanced overselling protection,
Order expiration and a full Saga remain technical debt outside Phase 6. This
runbook does not claim those capabilities were upgraded.
