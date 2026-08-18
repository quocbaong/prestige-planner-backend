# Gateway Service

Phase 3 public Spring Cloud Gateway boundary. Business routes remain in `legacy-monolith` until an individual route flag is enabled for a new service.

- Local port: 8080
- Docker port: 8080 (Docker DNS name: gateway-service)
- Profiles: local, docker, prod
- Health: /actuator/health/liveness, /actuator/health/readiness

The gateway contains routing and cross-cutting filters only; it has no database, entity, repository, business aggregation, or business controller.

Local routing:

- Gateway: `http://localhost:8080`
- Legacy upstream: `http://localhost:8099`
- All `/api/v1/**` routes go to legacy by default.
- `prestigeplanner.gateway.route-flags[]` enables an individual path on a new service. Lower `order` values run first; the legacy catch-all is `1000`.
