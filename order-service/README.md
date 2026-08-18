# Order Service

Phase 2 independent Spring Boot boundary for order-service. The sample Outbox/Kafka/Inbox flow is enabled only by the Docker profile and lives under `/internal/phase2`; no business route is moved.

- Local port: 8085
- Docker port: 8080 (Docker DNS name: order-service)
- Profiles: local, docker, prod
- Health: /actuator/health/liveness, /actuator/health/readiness

No business extraction is performed in Phase 1. This module has no dependency on another service, legacy-monolith, or shared domain model.
