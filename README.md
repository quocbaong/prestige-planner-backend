# Prestige Planner backend

Final microservice backend for Prestige Planner. Each service owns its runtime, data model, and deployment image; Java services are built through the root Maven reactor, while Chat and AI keep independent Node.js and Python lifecycles.

## Services

- `gateway-service` — public API gateway
- `auth-service`, `user-service` — identity and profiles
- `event-service`, `ticket-service`, `order-service`, `payment-service` — event commerce
- `notification-service` — notifications and email delivery
- `marketplace-service`, `chat-service`, `ai-service` — independently deployable optional services

API contracts live in `contracts/`. Runtime and production configuration lives in `deploy/`.

## Build and test

```powershell
mvn verify
npm --prefix chat-service ci
npm --prefix chat-service test
```

AI Service uses the commands documented in `ai-service/README.md`.

## Local Docker

Start the application stack:

```powershell
docker compose --profile all up -d --build
```

Add the observability stack when needed:

```powershell
docker compose -f docker-compose.yml -f docker-compose.observability.yml --profile all up -d --build
```

The main Compose file contains application services and required PostgreSQL, Kafka, Redis, and Mailpit dependencies. Prometheus, Grafana, Loki, Tempo, OpenTelemetry Collector, and exporters are isolated in `docker-compose.observability.yml`.

Run `deploy/scripts/verify-architecture.ps1` and `deploy/scripts/test-verify-architecture.ps1` to verify service and persistence boundaries.
