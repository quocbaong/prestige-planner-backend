# Event topic policy

The migration prefix is fixed: `prestige-planner.*.events.v1`. The sample uses `prestige-planner.order-created.events.v1` and its `.dlq` topic. The consumer performs two bounded retries with exponential backoff before publishing the original record and Spring Kafka failure headers to the DLQ. Production uses at least three brokers, replication factor 3, `acks=all`, `min.insync.replicas=2`, idempotent producers and the same bounded retry/DLQ rule.

Consumers must treat delivery as at-least-once, persist Inbox before the side effect, and use the immutable `eventId` as the deduplication key. A retry is safe; a DLQ requires alerting and an explicit replay decision. No domain-wide topic matrix or Saga is introduced in Phase 2.
