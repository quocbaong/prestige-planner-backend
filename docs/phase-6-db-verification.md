# Phase 6 database verification

## Ownership contract

- Ticket Service connects only to ticket_db with TICKET_DATABASE_URL,
  TICKET_DB_USERNAME and TICKET_DB_PASSWORD.
- Order Service connects only to order_db with ORDER_DATABASE_URL,
  ORDER_DB_USERNAME and ORDER_DB_PASSWORD.
- event_id, attendee_id, registration_id and ticket_type_id are scalar
  references only. There are no foreign keys between service databases.
- Legacy database credentials are not present in either Ticket or Order
  service configuration.

## Repeatable checks

Architecture and source/config boundary:

    ./infrastructure/scripts/verify-architecture.ps1

Database ACL, Flyway history, schema and FK boundary:

    ./infrastructure/phase6/phase6-db-verify.ps1
      -TicketUrl 'postgresql://<ticket-user>:<password>@<host>:<port>/ticket_db'
      -OrderUrl 'postgresql://<order-user>:<password>@<host>:<port>/order_db'
      -TicketCrossDatabaseUrl 'postgresql://<ticket-user>:<password>@<host>:<port>/order_db'
      -OrderCrossDatabaseUrl 'postgresql://<order-user>:<password>@<host>:<port>/ticket_db'

The database bootstrap applies REVOKE CONNECT FROM PUBLIC and grants database
access only to the owning service role.

## Verification evidence

- Ticket Service booted against a fresh PostgreSQL database and applied Flyway
  versions 1, 2, 3, 4; schema tables were ticket_types, tickets, qr_codes,
  migration_checkpoint and phase6_id_mapping.
- Order Service booted against a fresh PostgreSQL database and applied Flyway
  versions 1, 2, 3; schema tables were registrations, registration_items,
  migration_checkpoint and phase6_id_mapping. Migration 3 adds the compatible
  attendee_name and attendee_email snapshot fields to registrations.
- Ticket database contained only local foreign keys: qr_codes -> tickets and tickets -> ticket_types.
- Order database contained only the local registration_items -> registrations
  foreign key.
- The local PostgreSQL ACL check passed for owner access and denied Ticket to
  order_db and Order to ticket_db.
- TicketServiceLocalPostgresIntegrationTest and
  OrderServiceLocalPostgresIntegrationTest passed against PostgreSQL.
- Order compatibility tests verify attendee identity, quote-derived unit_price
  persistence and checkedInAt mapping without changing the FE JSON fields.
- Testcontainers variants remain available for Docker-enabled CI. They are
  skipped only when Docker is unavailable.

## Executed Phase 6 migration evidence

Execution date: 2026-08-21 UTC for Docker data; Testcontainers validation completed
on 2026-08-22 local time.

- core-db-bootstrap completed with exit code 0 after the bootstrap script was
  normalized to Unix line endings.
- Ticket Service was rebuilt from the current source and applied Flyway 1, 2, 3 and 4 against ticket_db.
- Order Service applied Flyway 1, 2 and 3 against order_db.
- phase6-db-verify.ps1 passed owner connectivity, cross-database denial,
  Flyway history, schema table ownership, local FK boundaries and checkpoint
  reconciliation.
- verify-architecture.ps1 passed the source/config boundary check.

The snapshot, delta and independent verify all produced the following matching
checkpoints:

| Checkpoint | Source | Destination | Checksum |
| --- | ---: | ---: | --- |
| ticket_types | 37 | 37 | f90b90b8f65f343db9a2f6911019326c |
| tickets_holder_status_qr | 2,539 | 2,539 | e8583618074378686cb58278862ba094 |
| qr_codes_relation | 4 | 4 | 6cc636023dd99259f3ca84b290c3424a |
| tickets_checked_in_at | 2,539 | 2,539 | ed1f4a29c52cfc69251362684cc749de |
| registrations_identity_amount_status | 472 | 472 | aa966f24b39f36d7fd685b904b595f9b |
| registration_items_unit_price | 472 | 472 | 6e97e7981b29db7bc2bbb7024c5b7128 |
| ticket_id_mapping | 2,580 | 2,580 | 3cf134a3606069d2410113b7cd3c9894 |
| order_id_mapping | 472 | 472 | 5e116dc12c2d6cbbb08a9a0ea4ab6c07 |

Every row had identical source/destination checksum and status MATCH.
The delta used 2026-08-21T17:50:37.0991877Z as DeltaFrom and also passed.

Evidence artifacts:

- infrastructure/phase6/evidence/phase6-snapshot.json
- infrastructure/phase6/evidence/phase6-delta.json
- infrastructure/phase6/evidence/phase6-verify.json
- infrastructure/phase6/evidence/phase6-boundary-evidence.txt
- infrastructure/phase6/evidence/phase6-testcontainers-evidence.txt

The legacy tickets table has no event_id; the backfill derives it from
the legacy ticket_types.event_id, while preserving the destination API and
ID mapping. CSV staging uses client-side \copy, so no server-file privilege
was granted to service roles.

## Phase 6 scope confirmation

Static QR remains the existing implementation. Reservation TTL, Dynamic QR,
advanced overselling protection and Order expiration/Saga are not included in
this migration. Payment remains on the existing Payment contract/mock adapter;
no real payment provider was integrated.
