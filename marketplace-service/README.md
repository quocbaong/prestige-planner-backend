# Marketplace Service

Phase 9 migration skeleton: an independent Java 21 + Spring Boot service. It
has no business implementation, persistence, UI, seed data, Kafka integration,
or dependency on another service or the legacy monolith.

- Local port: 8087
- Docker port: 8080 (Docker DNS name: `marketplace-service`)
- Profiles: `local`, `docker`, `prod`, `test`
- Health: `/actuator/health/liveness`, `/actuator/health/readiness`
- Metrics: `/actuator/prometheus`

The planned boundary is limited to Vendor catalog, RFP, Bid, and
Contract/booking. Those capabilities are deferred to a separate product
roadmap. No entity, repository, migration table, demo seed, payment,
notification, or frontend code belongs in this skeleton.

If Marketplace persistence is introduced later, the JPA-first persistence ADR
applies to the Java service.
