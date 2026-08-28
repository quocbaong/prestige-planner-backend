#!/bin/sh
set -eu

topics='prestige-planner.identity.user.events.v1
prestige-planner.identity.user.events.v1.dlq
prestige-planner.event.events.v1
prestige-planner.event.events.v1.dlq
prestige-planner.order.events.v1
prestige-planner.order.events.v1.dlq
prestige-planner.payment.events.v1
prestige-planner.payment.events.v1.dlq
prestige.notification.commands.v1
prestige.notification.commands.v1.DLQ
prestige-planner.analytics.events.v1
prestige-planner.analytics.events.v1.dlq'

echo "$topics" | while IFS= read -r topic; do
  /opt/kafka/bin/kafka-topics.sh \
    --bootstrap-server kafka:9092 \
    --create --if-not-exists \
    --topic "$topic" \
    --partitions 3 \
    --replication-factor 1
done
