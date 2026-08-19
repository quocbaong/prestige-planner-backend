# Phase 4 Auth/User cutover and rollback

1. Deploy `auth_db`/`user_db` Flyway migrations, Kafka topics `prestige-planner.identity.user.events.v1` and `.dlq`, Auth, User and JWKS validation with all three route flags disabled.
2. Run `phase4-backfill.ps1 -Mode snapshot`. Do not proceed unless every checkpoint is `MATCH` for count and deterministic checksum.
3. Set `LEGACY_IDENTITY_WRITES_ENABLED=false` and recreate legacy. Verify a direct legacy Auth/User/Feedback write returns `503 PHASE4_LEGACY_WRITES_FROZEN`; drain in-flight requests. This enforces one application writer.
4. Run `phase4-backfill.ps1 -Mode delta`, verify checkpoint rows, Outbox lag zero, Inbox consumption current and UUID reconciliation.
5. Enable `ROUTE_AUTH_SERVICE_ENABLED`, `ROUTE_USER_SERVICE_ENABLED` and `ROUTE_USER_FEEDBACK_ENABLED`. Run `phase-4-smoke-test.ps1`, including password reset, ADMIN feedback action and duplicate `UserRegistered` delivery.
6. Keep `LEGACY_IDENTITY_WRITES_ENABLED=false` throughout the rollback window. User Service is the only feedback/profile writer; Auth is the only credential/session writer.

## Rollback

1. Stop accepting identity writes at Gateway and reconcile post-cutover Auth/User changes back to the retained legacy snapshot.
2. Stop Auth/User writers before changing ownership.
3. Set the three `ROUTE_*` flags to `false` and `LEGACY_IDENTITY_WRITES_ENABLED=true`; recreate legacy and Gateway together.
4. Verify legacy login returns an HMAC token and protected Organizer traffic succeeds.
5. Never enable writers on both sides. Preserve every `userId` and record checkpoint IDs plus route configuration in the change ticket.

To return to Phase 4 after a rollback, freeze legacy again first, run delta reconciliation, enable the three service routes and only then resume Auth/User writers.