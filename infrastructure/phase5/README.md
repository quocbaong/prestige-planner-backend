# Phase 5 migration artifacts

`event-service` owns the Flyway history in `event-service/src/main/resources/db/migration` and connects only to `event_db`. `organizer_id`, `invited_by`, and `user_id` are UUID scalar references; no FK or query to `user_db`/`ticket_db` exists.

Record the UTC snapshot start time, run `phase5-backfill.ps1 -Mode snapshot -ReplaceDestination`, and require every table to report `MATCH`. Freeze legacy Event writers, then run `phase5-backfill.ps1 -Mode delta -DeltaFrom <snapshot-start-utc>` followed by `-Mode verify`. Only then enable `ROUTE_EVENT_SERVICE_ENABLED=true`. The script maps canonical columns explicitly, defaults legacy timezone to UTC, upserts deltas, backfills only `event.*` settings, and stores count/checksum evidence in `event_db.migration_checkpoint`.

Rollback after Event has accepted writes: set both `EVENT_WRITES_ENABLED=false` and `LEGACY_EVENT_WRITES_ENABLED=false`, run `phase5-rollback.ps1 -DeltaFrom <cutover-utc> -ConfirmReverseSync`, reconcile UUID/slug/count/checksum, disable the Event route, and only then restore `LEGACY_EVENT_WRITES_ENABLED=true`. A config-only route rollback is safe only before Event becomes the writer.

`event_outbox` carries `EventCreated`, `EventPublished`, `EventCancelled`; `EventCompleted` is reserved for the existing status transition when a downstream link requires it. Consumers must deduplicate in `event_inbox` by event UUID.
