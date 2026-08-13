# Event Service

Phase 1 independent Spring Boot boundary for event-service.

- Local port: 8083
- Docker port: 8080 (Docker DNS name: event-service)
- Profiles: local, docker, prod
- Health: /actuator/health/liveness, /actuator/health/readiness

No business extraction is performed in Phase 1. This module has no dependency on another service, legacy-monolith, or shared domain model.
