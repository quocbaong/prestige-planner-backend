# Prestige Planner backend — Phase 10

Multi-service repository for the migration communication and operations foundation.

The original application is preserved at `legacy-monolith` with its original package/resource boundary. Its public API remains unchanged; local port is 8099. Java services are independent Spring Boot applications in the Maven reactor. Chat Service is an independent Node.js 20 + Express CommonJS service, and AI Service is an independent Python 3.12 + FastAPI service; both are intentionally outside Maven.

Build Java services with the Maven reactor using `mvn verify`. Run an individual Java service locally from its module with `mvn spring-boot:run -Dspring-boot.run.profiles=local`; Docker uses profile `docker` and container port 8080. Build and test Chat with `npm --prefix chat-service ci`, `npm --prefix chat-service test`, and `npm --prefix chat-service run lint` (local Chat port 8089, Docker port 8080). Build and test AI independently with the commands in `ai-service/README.md` (local AI port 8090, Docker port 8080).

Build and start the complete Phase 2 stack with one command:

```powershell
docker-compose --profile all up -d --build
```

Compose profiles are `core`, `commerce`, `communication`, `ai`, `observability`, and `all`. Every service is built as its own image and runs as an independent container; the `all` profile only orchestrates them together. Marketplace, Chat, and AI are skeletons only: no business endpoint, persistence, UI, Kafka, AWS, model provider, RAG, or WebSocket implementation is included. AI is not a Maven module and has a separate Python lint/test/audit lifecycle. Run `infrastructure/scripts/verify-architecture.ps1` and `infrastructure/scripts/test-verify-architecture.ps1` for architecture gates.

Java service POMs may not depend on `legacy-monolith`, another service artifact, or shared domain artifacts. Chat is checked by its package.json boundary and AI by its Python dependency/source boundary; neither may contain forbidden legacy, persistence, broker, cloud, or feature dependencies. `infrastructure/scripts/verify-architecture.ps1` is the architecture gate and is intended to run before the Maven/npm/Python checks; no CI/CD pipeline is added in Phase 10.
