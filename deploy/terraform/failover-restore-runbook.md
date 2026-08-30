# Failover / restore runbook

1. Declare the incident, freeze risky writes if payment reconciliation is involved, and capture current UTC time.
2. Check `pg_replication_lag_seconds`, RDS events, `pg_stat_replication`, Kafka under-replicated partitions, consumer lag/DLQ, and Redis failover status. Do not cut over while lag is unknown.
3. For a database incident, fail over the Multi-AZ primary using the managed RDS operation. Verify the write endpoint DNS, TLS, application connectivity, and `select pg_is_in_recovery()` is false on the writer. Read replicas are for reads only until promoted deliberately.
4. For Kafka, require `UnderReplicatedPartitions = 0`, ISR healthy on all three brokers, and consumer lag below the operational threshold. Pause affected publishers if the DLQ grows.
5. For Gateway, ALB health checks must show two healthy instances before reopening traffic. Keep service subnets private and use the ALB DNS only.
6. For restore, restore to a new isolated instance at the approved PITR timestamp, run the verification in `backup-policy.md`, compare sentinel counts/checksums, then obtain approval before any controlled promotion and endpoint switch.
7. After recovery, replay only unprocessed outbox rows, verify Inbox uniqueness by `event_id`, inspect DLQ, reconcile payments, and attach metrics/log evidence to the incident.

Recovery gate: Core and Payment replication lag within the agreed SLO (target <= 30 seconds; alert at 30 seconds), zero unknown/unhealthy Kafka ISR, no unexplained DLQ messages, two healthy Gateway instances, successful restore verification, and secret-store resolution from a clean deployment.
