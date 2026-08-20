# Giai đoạn 5 — Event extraction boundary and cutover

## Compatibility

The contract in `contracts/openapi/event-service.yaml` preserves public listing/detail, organizer CRUD, venue CRUD, schedule/timeline CRUD, invitation accept/create/list, template list/create, attendee review list/upsert, admin event approve/suspend/bulk actions, publish and toggle-sales. UUIDs, slugs, event status values, approval flags, sales flag, timestamps, `timezone` (UTC default for legacy rows), and response field names remain stable. Organizer identity is taken from JWT `userId`; profile name/email are intentionally nullable because Event does not read `user_db`.

The route is disabled-first (`ROUTE_EVENT_SERVICE_ENABLED=false`). Snapshot, delta, writer freeze and checksum reconciliation are required before enabling it. Rollback is route flag off plus legacy writer restore only after the reverse reconciliation window.

## Ownership/read endpoint matrix

| Existing Dashboard/Report field or export | Owner after Phase 5 | Event-owned endpoint / contract | Cutover |
|---|---|---|---|
| Organizer overview: total events, event list, status, title, dates, city, category | Event | `GET /api/v1/organizer/events`; `GET /api/v1/organizer/events/{id}`; `EventSummary`/`EventResponse` | 5 |
| Public event list/featured/upcoming/detail | Event | `GET /api/v1/events`, `/featured`, `/upcoming`, `/{slug}` | 5 |
| Schedule/timeline rows in detail/report | Event | public and organizer schedule/timeline endpoints | 5 |
| Event venue rows | Event | organizer venue CRUD | 5 |
| Approval/pending/sales state | Event | organizer submit/publish/toggle and admin approve/suspend | 5 |
| Event-owned page views, ticket clicks, checkout count, completed count, checked-in count | Event read model | `GET /api/v1/organizer/events/{eventId}/metrics` → `MetricResponse`; updated by contract events | 5 |
| Ticket types, sold quantity, max quantity, ticket price | Ticket | Ticket Service API/projection event; never a Ticket DB query from Event | 6 |
| Attendees/registrations/orders and conversion completed | Order + Ticket | Order/Ticket read APIs; Event owns only metric counters | 7/8 |
| Check-in density | Ticket | Ticket analytics endpoint keyed by event UUID | 7 |
| Revenue, average order, revenue series, financial export | Payment + Order | Payment/Order report contracts | 9/10 |
| Audience segment, attendee profile, user rating | User + Order + Event review | User/Order APIs and Event review API; no cross-DB join | 4/7 |
| Conversion funnel reach/interested | Event | Event `MetricResponse` pageViews/ticketClicks; fallback legacy data remains until dedicated collector cutover | 5, close 11 |
| Conversion funnel checkout/completed | Order + Ticket | Order/Ticket analytics contract | 7/8 |
| Admin total events/category | Event | Event admin list/metric contract | 5 |
| Admin total attendees | User + Order | User/Order aggregate contract | 7 |
| Admin total revenue/monthly revenue | Payment | Payment aggregate contract | 9 |
| Organizer report event rows/status/date | Event | Event organizer list/detail | 5 |
| Organizer report registrations/tickets | Order + Ticket | Order/Ticket report export/read contract | 7/8 |
| Organizer report transactions/withdrawals/financial export | Payment | Payment finance/report contract | 9/10 |
| Admin dashboard/export mixed fields | Aggregator (temporary legacy) | Legacy route retained as compatibility facade; source ownership above | Until 11 |

No dashboard/report field is intentionally unowned. The legacy aggregate routes may remain only as a documented temporary facade through Phase 11; each row has a destination owner and closure phase.

## Event settings namespace

`system_settings` is split by namespace. Event Service owns only `event.*` policy keys (for example `event.defaultTimezone`, `event.registrationDeadlinePolicy`, `event.approvalRequired`, `event.salesPauseAllowed`, and `event.maxAttendeesPolicy`) in `event_settings`. `GET/POST /api/v1/admin/settings/event` is the compatible admin contract for this namespace. Finance, API/email, security, and branding namespaces stay with Payment, Notification, Auth, and platform/User respectively and are not copied into `event_db`.

## Events and reliability

Event writes are transactional with `event_outbox`: `EventCreated`, `EventApprovalRequested`, `EventApproved`, `EventPublished`, and `EventCancelled` are emitted only for their matching transitions. `EventCompleted` is reserved for a real existing completion transition and is not synthesized by a migration. A locked Outbox relay publishes with retry/backoff after Kafka acknowledgement. Consumers use `event_inbox(event_id primary key)` for idempotency. No User/Ticket database connection exists; publish temporarily uses an idempotent REST compatibility command and persists only the returned Ticket read projection until Phase 6.

## Route safety

`/api/v1/organizer/events/*/ticket-types/**` has its own lower-order Ticket route. Event routes are explicit (root, one-level event detail, schedules, timelines, invitations) and do not use a generic Event catch-all that could consume ticket-types.

Publish, submit-approval, toggle-sales and metrics each have an explicit Gateway route. Both the legacy and Event writer can be frozen independently for final delta and reverse-delta rollback.
