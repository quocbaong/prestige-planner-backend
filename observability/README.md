# Observability baseline

All active services emit JSON logs with `service`, `traceId`, `spanId`, `correlationId`, `eventId`, `aggregateId`, `outcome`, and `errorCode` fields. Actuator exposes Prometheus metrics.

Local Compose includes Prometheus, Kafka/PostgreSQL exporters, an OpenTelemetry Collector, Tempo, Loki, Promtail and Grafana. Promtail ships Docker logs to Loki; OTLP traces are retained in Tempo. Production runs the same stack: `scripts/deploy.sh` starts it after the application is live (needs `GRAFANA_ADMIN_PASSWORD` in `.env`; a failure there never rolls the deploy back), traces are sampled at `MANAGEMENT_TRACING_SAMPLING_PROBABILITY` (default 0.1), and every UI binds to 127.0.0.1 — open Grafana through `ssh -L 3000:localhost:3000 <user>@<server>`.

Minimum alert coverage is in `alerts.yml`: service health, HTTP 5xx, Kafka lag, sample DLQ presence, and Core/Payment replication lag. The local profile provisions the `Prestige Planner platform Overview` Grafana dashboard. A platform sample trace must contain Gateway, REST, Outbox, Kafka producer and Kafka consumer spans under one trace ID.
