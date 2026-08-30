# Contracts

OpenAPI, AsyncAPI, schemas and examples are process-boundary contracts only. They are not shared Java DTOs, entities or repositories.

The event envelope is immutable at `v1` and requires `eventId`, `eventType`, `schemaVersion`, `occurredAt`, `producer`, `correlationId` and `payload`; `traceparent` is propagated when available. Topic names use `prestige-planner.*.events.v1`. Delivery is at-least-once: retry with bounded exponential backoff, then publish the original event plus failure metadata to the matching `.dlq` topic. Consumers must Inbox-deduplicate on `eventId` before a side effect.

Run `powershell -ExecutionPolicy Bypass -File ./tools/contracts/contract-check.ps1` (or `pwsh` on PowerShell 7) from `prestige-planner-backend`. It runs deterministic OpenAPI/AsyncAPI structural lint and v1 compatibility checks, and optionally invokes Redocly/AsyncAPI CLIs when `CONTRACT_USE_EXTERNAL_CLI=1`. Exit code `0` means valid; `10` means lint/parse/required-field failure; `11` means a breaking change. This is intentionally a manual/Maven-invocable check; no CI/CD integration is added in the migration workstream.
