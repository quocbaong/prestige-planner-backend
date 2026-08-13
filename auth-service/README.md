# Auth Service

Phase 1 independent Spring Boot boundary for auth-service.

- Local port: 8081
- Docker port: 8080 (Docker DNS name: auth-service)
- Profiles: local, docker, prod
- Health: /actuator/health/liveness, /actuator/health/readiness

No business extraction is performed in Phase 1. This module has no dependency on another service, legacy-monolith, or shared domain model.
