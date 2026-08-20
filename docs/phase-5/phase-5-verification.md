# Phase 5 verification

Date: 2026-08-21

## Implemented

- Event/Venue/Schedule/Timeline/Invitation/Template/Review lifecycle and authorization boundary.
- Correct approval semantics: approval no longer emits `EventPublished`; publish and toggle-sales validate state.
- Review upsert, unique slug, merged date validation, public-only schedule/timeline isolation and child ownership checks.
- Ticket ownership bridge: idempotent REST compatibility command; Event stores a read projection only.
- Explicit Gateway routes for publish, submit-approval, toggle-sales and metrics; Ticket route has higher priority.
- Transactional Event outbox, locked batch relay, Kafka acknowledgement, retry/backoff and correlation-aware envelope.
- Idempotent inbox consumer for Event-owned metrics.
- Canonical snapshot/delta/checksum with UUID/slug/timezone mapping, ticket read-projection sync and `event.*` settings reconciliation.
- Legacy/Event writer freeze flags, reverse-delta rollback script and Gateway smoke script.
- OpenAPI/AsyncAPI and Dashboard/Report ownership documentation.
- Lazy Event ownership shadow bridge keeps post-cutover Event creation compatible with legacy Ticket CRUD/publish without cross-database access.
- Ticket snapshots are refreshed through REST and reconciled (including deletion) before calculating attendee count and revenue.
- Bean Validation, state-transition guards and compatible error envelopes protect migrated commands.
- Outbox delivery has bounded retry/dead-letter state; migration and reverse migration preserve timezone and reconcile deletions.
- Real JWT role claims map to Spring ROLE_* authorities.
- Legacy Event shadows preserve Event Service UUIDs; legacy-only creates still receive UUIDs at PrePersist.
- Kafka bootstrap owns Event/Analytics topics and their DLQs.
- Ticket compatibility snapshots preserve the Legacy updatedAt value so canonical checksums remain stable.

## Automated evidence

| Gate | Result |
|---|---|
| Event Service tests | PASS — 10/10, including 2 PostgreSQL/Flyway Testcontainers tests |
| Gateway tests | PASS — 8/8 |
| Legacy monolith tests | PASS — 16/16, including Event ownership shadow REST bridge |
| Contract checker | PASS |
| Frontend API boundary | PASS |
| Frontend production build | PASS; existing large-chunk warning remains outside Phase 5 |
| Docker Compose config validation | PASS |
| Phase 5 PowerShell syntax validation | PASS |

## Operational cutover evidence

The complete local cutover and rollback rehearsal passed on 2026-08-21 against the Docker Compose target dataset.

| Runtime gate | Result |
|---|---|
| Core stack health | PASS — PostgreSQL, Kafka, Redis, Auth, User, Legacy, Event and Gateway healthy |
| Snapshot backfill | PASS — 9/9 canonical checkpoints MATCH (initially 19 Events and 36 Ticket projections) |
| Legacy writer freeze | PASS — LEGACY_EVENT_WRITES_ENABLED=false confirmed inside the running container |
| Final delta and independent verify | PASS — 9/9 checkpoints MATCH |
| Real-token Gateway smoke | PASS — Organizer/Admin login and create → submit → approve → publish/default-ticket → toggle → public detail → metrics |
| Smoke identity | PASS — Event ef5a845f-9a30-4d01-8511-d6c6761ae6f6, slug phase-5-smoke-e3ddfffd |
| Outbox/Kafka relay | PASS — EventCreated, EventApprovalRequested, EventApproved, and EventPublished published with zero retries and no dead letter |
| Reverse-delta rollback | PASS — both writers frozen, reverse sync applied from the cutover timestamp |
| Post-rollback reconciliation | PASS — 9/9 MATCH (21 Events, 37 Ticket projections, all child tables/settings) |
| Route-off rollback | PASS — Gateway served the reverse-synced Event from Legacy with the same UUID |
| Final re-cutover delta | PASS — 9/9 MATCH |
| Final runtime state | PASS — Event writes true, Event route true, Legacy Event writes false |
| Final Gateway read | PASS — Event Service served the preserved UUID and live Ticket projection |

## Gate decision

Phase 5 is complete for the local target environment. Code, contracts, database migration, authorization, outbox/inbox reliability, canonical backfill, real-token smoke, rollback rehearsal, and final cutover state all have executable PASS evidence.

A production deployment remains a separate environment-specific release operation; it must repeat the same runbook with production secrets, change approval, backup, and monitoring, but it is not an outstanding Phase 5 code gap.