# Phase 4 verification

Verified on 2026-08-19 (Asia/Bangkok). Status: **COMPLETE**.

## Runtime

- Docker Compose project: `prestige-planner-phase4`, profile `core`.
- Gateway: `http://localhost:8080`; all Phase 4 route flags are enabled.
- PostgreSQL: Docker is the project database at `localhost:55432`. This avoids collision with the Windows PostgreSQL instance and keeps one authoritative project data volume.
- Mailpit UI: `http://localhost:8026`; SMTP: `localhost:1026`.
- Gateway, Auth, User, legacy monolith, Event, Ticket, PostgreSQL, Redis, Kafka and Mailpit are healthy.
- Active Auth access tokens are RS256 and include a `kid`; Gateway/legacy also accept legacy HMAC tokens during coexistence.

## Automated verification

- Backend: 27 tests passed (legacy 13, Auth 2, User 6, Gateway 6); 0 failures/errors/skips.
- Frontend: production Vite build passed.
- Frontend API boundary: passed; one Gateway Axios instance and no direct service/legacy URL.
- OpenAPI/AsyncAPI structural lint and v1 compatibility: passed.
- End-to-end smoke: register/duplicate, resend and verify OTP, forgot/verify-reset/reset password, three-role login/RBAC, profile and feedback persistence, refresh rotation, logout/session revocation, JWKS/RS256, legacy HMAC coexistence, Kafka Outbox/Inbox duplicate delivery and cross-database `userId` reconciliation passed.
- Runtime resilience: malformed identity events were retried and published to the Kafka DLQ; duplicate valid events produced one Inbox row and one profile.
- Runtime rollback: routes were disabled before enabling the legacy writer, login and protected organizer traffic returned to the monolith (HS384), then the legacy writer was frozen before restoring all Phase 4 routes. Both services returned healthy and Auth issued RS256 again.
- Legacy single-writer enforcement: direct mutating Auth/User/Feedback traffic to the monolith returns HTTP 503 while Phase 4 owns those routes.
- Feedback migration was additionally exercised with a temporary non-empty legacy record; row count, UUID, fields and checksum matched exactly, then the fixture was removed and delta reconciliation returned to `MATCH`.

## Migration reconciliation

Snapshot and delta checkpoints are persisted in each destination database as `MATCH`.

| Dataset | Rows | Checksum |
|---|---:|---|
| credentials | 127 | `29966f25c4fb02307247bf79099e78a7` |
| refresh sessions (delta) | 3 | `71c28f9993fa98cbfd0fe68b167e5263` |
| users | 127 | `ebe0167e7c4cea7d36f0d506fcb8d958` |
| organizers | 3 | `4fb440cf96e01fa4abf59eec7de78168` |
| attendees | 125 | `3b42cf68266cf9b0ad110244f48e2baa` |
| feedback | 0 | `d41d8cd98f00b204e9800998ecf8427e` |

Delta reconciliation scopes destination checksums to UUIDs owned by the monolith snapshot. This preserves strict verification of migrated records while allowing valid users created natively in Auth/User during coexistence.

## Repeatable commands

```powershell
powershell -ExecutionPolicy Bypass -File docs/phase-4/phase-4-smoke-test.ps1
powershell -ExecutionPolicy Bypass -File docs/phase-4/phase-4-rollback-smoke.ps1
mvn -pl legacy-monolith,auth-service,user-service,gateway-service test
powershell -ExecutionPolicy Bypass -File tools/contracts/contract-check.ps1
```

Run the frontend checks from `prestige-planner-frontend`:

```powershell
npm run build
npm run check:api-boundary
```