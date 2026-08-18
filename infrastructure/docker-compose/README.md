# Compose topology

The repository root `docker-compose.yml` is the Phase 2 local topology. It uses Docker DNS service names and container port 8080. Profiles: `core`, `commerce`, `communication`, `ai`, `observability`, `all`. It adds separate Core/Payment PostgreSQL ownership, Kafka/Kafka UI, Redis, health-gated startup, Prometheus, Loki, Tempo, Grafana and the required exporters. Business routes remain unchanged; new HTTP paths remain internal Phase 2 verification hooks only.
