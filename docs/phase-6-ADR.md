# ADR Phase 6 — Ticket / Order extraction

## Decision

- Ticket Service owns `ticket_types`, `tickets`, `qr_codes`, ticket status and the existing static QR/check-in behavior. Its database is `ticket_db` and its Flyway history is local to the service.
- Order Service owns the compatible `registrations` model (the order aggregate), status, amount and order items. Its database is `order_db` and its Flyway history is local to the service.
- UUIDs are preserved during backfill. `event_id`, `attendee_id`, `registration_id` and `ticket_type_id` are external references only. There are no cross-database foreign keys and no service opens a legacy or another service database.
- FE paths and JSON fields remain unchanged: ticket types, register, confirm, attendee registrations and organizer registrations. Gateway has one writer per path; disabling the route is the rollback switch.
- Order calls Ticket through `POST /api/v1/internal/ticket-types/quote`, `POST /api/v1/internal/tickets/issue`, `POST /api/v1/internal/tickets/{registrationId}/confirm` and `GET /api/v1/internal/tickets?registrationId=...`. Ticket calls no Order database.
- Event metadata is obtained from Event's internal ownership endpoint. Mixed dashboard/report views are explicitly split: Order reports registration/amount fields and Ticket reports ticket/sold/check-in/QR fields. A future aggregator may call both read endpoints; it must not join databases.
- The Phase 5 Event-owned GET /api/v1/organizer/events/{eventId}/metrics path remains owned by Event. Ticket dashboard metrics are exposed at GET /api/v1/organizer/events/{eventId}/ticket-metrics; Ticket reports are exposed at GET /api/v1/organizer/events/{eventId}/ticket-report. Order read endpoints use the explicit order-metrics and order-report paths. Gateway has one writer for each path.
- Payment remains behind the Payment Provider contract. Phase 6 uses the existing mock adapter and returns the compatible pending URL; no real provider is integrated.

## Compatibility and non-goals

Static QR, no reservation TTL, mock payment and the current check-in behavior are technical debt carried forward. This ADR does not claim Dynamic QR, reservation, overselling protection, order expiration or a full Saga. No commerce feature is added.

## Cutover / rollback

Snapshot, delta and verify checkpoints compare counts and checksums. Ticket reconciliation covers ticket holder/status and QR relation; Order reconciliation covers registration ID/status/amount and item mapping. Enable only the explicit Gateway route after verification. Rollback disables the route, restores the legacy writer, reverse-syncs the checkpoint window and re-verifies.
