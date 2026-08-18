# Prestige Planner backend — Phase 2

Maven multi-module monorepo for the migration communication and operations foundation.

The original application is preserved at `legacy-monolith` with its original package/resource boundary. Its public API remains unchanged; local port is 8099. The 11 new modules are independent Spring Boot skeletons and do not extract business code in Phase 1.

Build the complete Maven reactor with `mvn verify`. Run an individual service locally from its module with `mvn spring-boot:run -Dspring-boot.run.profiles=local`; Docker uses profile `docker` and container port 8080.

Build and start the complete Phase 2 stack with one command:

```powershell
docker-compose --profile all up -d --build
```

Compose profiles are `core`, `commerce`, `communication`, `ai`, `observability`, and `all`. Every service is built as its own image and runs as an independent container; the `all` profile only orchestrates them together. Run `infrastructure/scripts/verify-phase2.ps1` for the final Phase 2 gate.

Service POMs may not depend on `legacy-monolith`, another service artifact, or shared domain artifacts. `infrastructure/scripts/verify-architecture.ps1` is the architecture gate and is intended to run before Maven in CI/local verification; it avoids adding a network-only Maven plugin to the Phase 1 offline build.
