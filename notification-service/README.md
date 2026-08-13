# Notification Service

Phase 1 independent Spring Boot boundary for notification-service.

- Local port: 8088
- Docker port: 8080 (Docker DNS name: notification-service)
- Profiles: local, docker, prod
- Health: /actuator/health/liveness, /actuator/health/readiness

No business extraction is performed in Phase 1. This module has no dependency on another service, legacy-monolith, or shared domain model.
