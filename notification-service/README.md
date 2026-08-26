# Notification Service

Phase 8 extracted Spring Boot boundary for the existing notification/email flows.

- Local port: 8088
- Docker port: 8080 (Docker DNS name: notification-service)
- Profiles: local, docker, prod
- Own database: `notification_db` (Flyway `notifications`, `broadcasts`, inbox, and email deliveries)
- Compatibility paths: `/api/v1/notifications`, `/api/v1/notifications/{id}/read`, `/api/v1/notifications/read-all`, `/api/v1/admin/broadcast`
- Health: /actuator/health/liveness, /actuator/health/readiness

The service does not connect to a domain database. Production event ingress is Kafka topic `prestige.notification.commands.v1`; the listener uses manual acknowledgement only after the inbox/notification/email transaction commits. Retries use backoff and publish failed records to `prestige.notification.commands.v1.DLQ`. Runtime event processing uses `notification_inbox` plus stable source-event uniqueness for idempotency. Email delivery is dispatched after commit and SMTP errors are recorded without propagating to the source transaction.

The internal HTTP event/email endpoints remain only as a migration/debug compatibility path. Auth, Event, Order, and Payment publishers use their local outboxes for durable delivery.
