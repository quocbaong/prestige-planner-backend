# Phase 6 - Final Verification Record

## Acceptance result

Phase 6 is 100% accepted for the agreed scope.

- Verification captured: 2026-08-23T18:47:38.4111168Z (2026-08-24 01:47:38 ICT).
- Git commit: d2990edb1260db0b331e5bad4bc9af2b426fe338.
- Worktree state: dirty (reported in the manifest; no dirty state was hidden).
- Final manifest: infrastructure/phase6/evidence/final/phase6-final-manifest.json.
- Final manifest SHA-256: 6C34DA227D52416EAE2A1FC64AF5A9BEC85FAD31FFB8B3A3D03E8145CBBD10C4.
- Manifest result: PASS.
- Payment Service: unchanged in the Phase 6 change set.

Environment observed by preflight:

- Java 21.0.5.
- Maven 3.9.9.
- Docker Engine 28.5.1.
- PostgreSQL 16.14.
- Gateway http://localhost:8080.
- Event 391e19a5-7a82-42cb-8e2a-6557a6fd4d3b.
- Ticket type 04770e8a-8323-43d5-b1f9-10f8e7178487.

## Test totals

Root Maven reactor evidence:

- Total: 93.
- Passed: 93.
- Failures: 0.
- Errors: 0.
- Skipped: 0.
- Required skipped: 0.
- Ticket Service: 18 tests.
- Order Service: 19 tests.
- Gateway: 17 tests.
- Legacy compatibility: 16 tests.
- PostgreSQL/Testcontainers integration ran and passed.

Commerce smoke evidence contains 95 assertions across 17 steps with 0 failures. Re-cutover smoke contains 33 assertions with 0 failures.

## Acceptance gates

All required gates are PASS in the final manifest:

| Gate | Result |
|---|---|
| Preflight | PASS |
| Maven and Surefire | PASS |
| PostgreSQL integration | PASS |
| Security and ownership | PASS |
| Transaction, idempotency and integrity | PASS |
| Static QR | PASS |
| Contract | PASS |
| Architecture | PASS |
| DB isolation and Flyway | PASS |
| Migration reconciliation | PASS |
| Observed cutover state | PASS |
| Cutover rollback baseline | PASS |
| Automated commerce smoke | PASS |
| Rollback rehearsal | PASS |
| Re-cutover rehearsal | PASS |
| Scope check | PASS |
| Final runtime state | PASS |

The commerce smoke verified Gateway security negatives, registration, mock payment, confirmation idempotency, attendee and organizer reads, metrics/report ownership, static PNG QR download and ZXing decode, check-in, duplicate check-in rejection, wrong-event rejection, wrong-owner rejection, stable QR identity, sold quantity and realPaymentProviderCalled=false.

## Observed final runtime

Observed after re-cutover:

    LEGACY_TICKET_ORDER_WRITES_ENABLED=false
    TICKET_WRITES_ENABLED=true
    ORDER_WRITES_ENABLED=true
    phase6Owner=microservices

Gateway Phase 6 routes were observed on Ticket Service and Order Service. No dual writer was observed. Final container health and writer probes passed.

Rollback window observed in UTC:

- Baseline delta: 2026-08-23T18:44:20.8373465Z.
- Rollback freeze: 2026-08-23T18:45:13.4012170Z.
- Reverse-sync: 2026-08-23T18:45:17.1792825Z.
- Re-cutover checkpoint verification: 2026-08-23T18:47:33.1832060Z.
- All eight rollback and re-cutover checkpoints were MATCH.

## Commands executed

Commands were run from the backend root. Credentials and tokens are intentionally omitted.

    mvn clean test -Dphase6.postgres.integration=true
    .\tools\contracts\contract-check.ps1
    .\infrastructure\scripts\verify-architecture.ps1
    .\infrastructure\phase6\phase6-db-verify.ps1
    .\infrastructure\scripts\verify-db-isolation.ps1
    .\infrastructure\phase6\phase6-final-verify.ps1 -Gateway http://localhost:8080 -AttendeeToken REDACTED -OrganizerToken REDACTED -OtherOrganizerToken REDACTED -EventId FIXTURE -TicketTypeId FIXTURE -RunRollbackRehearsal -ConfirmStateTransitions

## Evidence checksums

| Evidence | SHA-256 |
|---|---|
| infrastructure/phase6/evidence/final/phase6-final-manifest.json | 6C34DA227D52416EAE2A1FC64AF5A9BEC85FAD31FFB8B3A3D03E8145CBBD10C4 |
| infrastructure/phase6/evidence/final/maven-summary.json | 31F46298813E908235439D0DAB6313EB5A0AA1ED883AF2BBB11D4F386A072FBE |
| infrastructure/phase6/evidence/final/commerce-smoke.json | CF52FDBE22CC5D87E9DA5729CED624FCFAA8326342AA5D1A2C8372AF9AF75C74 |
| infrastructure/phase6/evidence/final/migration-verify.json | 10629583CBCEC5644C2147E9927AE6A51FFFFB2AD72239A8A28ADE696A669DB5 |
| infrastructure/phase6/evidence/final/rollback-reverse-sync.json | 5333ADA2D0D00236519F396DB27937F8BCB959F0D0B1215C533A063D8BF01E0B |
| infrastructure/phase6/evidence/final/rollback-checkpoints.json | 3971B9A06DE3FC3738C595D42BEC4D16DA6012B33D89D99FFC3D7F93F96AA22C |
| infrastructure/phase6/evidence/final/recutover-checkpoints.json | A6BBE750BE2EE0723110071B72454CBB89ADCA2F0580FB10025C5AB4B3A2CDEA |
| infrastructure/phase6/evidence/final/recutover-commerce-smoke.json | ECB0F56D18B514024D75B459A27E4F499A611836B4C68CC884DB95A753522AB1 |
| infrastructure/phase6/evidence/final/final-runtime-observed.json | F88485E8CE0FA4C6CEE5B55F93CC5A601A502F311D1508B3F4F76FB4BA8D1490 |

The manifest evidence list contains 42 hashed entries, all captured under the verification commit, and the final secret scan passed. Evidence contains no JWT, Authorization header, service token or database password.

## Explicit out-of-scope technical debt

This acceptance does not add or claim:

- Dynamic QR; QR remains static and internally generated.
- Reservation TTL or inventory reservation.
- Advanced overselling protection.
- Order expiration.
- Full Saga orchestration.
- Real payment provider, payment webhook, refund or ledger.
- Runtime commerce dependency on the legacy service.
- Any Payment Service change.

Phase 6 is closed at the agreed extraction, compatibility, cutover, rollback and re-cutover scope. No Phase 7 feature was developed.