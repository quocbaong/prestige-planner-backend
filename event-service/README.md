# Event Service — Phase 5

Event Service owns Event, Venue, Schedule, Timeline, Invitation, Event Template, Review, `event.*` policy settings, Event-owned metrics and its transactional outbox. It stores User IDs as UUID references and does not connect to `user_db` or `ticket_db`.

## Runtime

- Local port: `8083`; Docker port: `8080`.
- Database: `EVENT_DATABASE_URL` / `event_db`.
- JWT: `AUTH_JWKS_URI` and `AUTH_ISSUER`.
- Outbox: `EVENT_OUTBOX_PUBLISHER_ENABLED=true`.
- Writer freeze: `EVENT_WRITES_ENABLED=false` during reconciliation or rollback.
- Phase 5 ticket compatibility: `TICKET_COMPATIBILITY_URL` and mandatory production `EVENT_COMPATIBILITY_TOKEN`.

The publish command calls the idempotent legacy Ticket compatibility port until Phase 6 and stores only the returned read projection. Event Service never creates or mutates ticket inventory itself.

## Migration and cutover

Use `infrastructure/phase5/phase5-backfill.ps1` for canonical snapshot/delta/checksum, `phase5-smoke-test.ps1` for the Gateway flow, and `phase5-rollback.ps1` for reverse delta. Keep `ROUTE_EVENT_SERVICE_ENABLED=false` until every checkpoint is `MATCH` and the smoke test passes.

## Verification

Run from the backend root:

```powershell
mvn -pl event-service,gateway-service -am test
mvn -pl legacy-monolith test
.\\tools\\contracts\\contract-check.ps1
```

PostgreSQL/Flyway integration tests use Testcontainers and are skipped only when Docker is unavailable.
