# Observability baseline

All services and the legacy compatibility process emit JSON logs with `service`, `traceId`, `spanId`, `correlationId`, `eventId`, `aggregateId`, `outcome`, and `errorCode` fields. Actuator exposes Prometheus metrics.

Local Compose includes Prometheus, Kafka/PostgreSQL exporters, an OpenTelemetry Collector, Tempo, Loki, Promtail and Grafana. Promtail ships Docker logs to Loki; OTLP traces are retained in Tempo. Production sends the same streams to the approved centralized logging/OTel backend.

Minimum alert coverage is in `alerts.yml`: service health, HTTP 5xx, Kafka lag, sample DLQ presence, and Core/Payment replication lag. The local profile provisions the `Prestige Planner platform Overview` Grafana dashboard. A platform sample trace must contain Gateway, REST, Outbox, Kafka producer and Kafka consumer spans under one trace ID.
