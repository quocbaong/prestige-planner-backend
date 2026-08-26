# Phase 8 — notification/email extraction

Scope is limited to the existing in-app notification list/read/read-all UX, admin broadcast flow, and existing email templates/delivery. Push, SMS, preferences, scheduling, mobile notification, and a general notification platform are intentionally out of scope.

## Cutover

1. Start `notification-service` with its own `notification_db`; Flyway creates the schema without foreign keys to domain databases.
2. Run `tools/phase8-backfill-notifications.ps1 -Mode Initial` with the legacy and notification PostgreSQL URLs. The source query selects `data` as JSONB (it does not cast an already-JSONB value through `NULLIF`). The target import runs inside `BEGIN`/`COMMIT` with `ON_ERROR_STOP`, preserves UUID/read/sent state, and performs database-enforced `EXCEPT` reconciliation for UUID totals, missing/extra IDs, read state, sent state and JSON payloads.
3. While legacy is still a writer, rerun with `-LegacyWriterActive` to update notification `is_read/read_at` and broadcast `status/sent_at/sent_count` state. Before Gateway cutover, run `-Mode Final -LegacyWriterActive`; after cutover do not use that switch—Notification Service is the only writer.
4. Enable `ROUTE_NOTIFICATION_SERVICE_ENABLED` at the gateway. The existing frontend paths remain `/notifications`, `/notifications/{id}/read`, `/notifications/read-all`, `/admin/broadcast`.

The Notification Service receives immutable snapshots from the monolith after source commit. Its inbox uses the stable event ID, and notification rows have a source-event uniqueness guard. Email is queued in the notification DB and sent after that transaction commits; SMTP failures become `FAILED` and are logged without throwing into the source transaction.

Broadcast recipients are requested from User Service through an internal HTTP snapshot endpoint. Notification Service never opens a user/event/order database connection or performs a cross-domain SQL join.

## Verification

- Contract and authorization: `mvn -pl notification-service,legacy-monolith,user-service,gateway-service -am test`.
- Backfill: run `-Mode Initial`, then `-Mode Final -LegacyWriterActive` before cutover. The script itself aborts on `EXCEPT` mismatches; do not rely on a printed PASS line alone.
- Email smoke test with the compose mail test server: start `mailpit`, trigger registration confirmation, withdrawal, OTP, and invitation flows, then inspect `http://localhost:8025`; SMTP failures are recorded in `email_deliveries.status=FAILED` and are not thrown to the source request.
- Docker Desktop was unavailable in this environment, so the Mailpit smoke step is documented but not executed here; unit/context tests and compose configuration validation passed.
