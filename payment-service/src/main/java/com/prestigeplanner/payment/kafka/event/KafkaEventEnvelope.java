package com.prestigeplanner.payment.kafka.event;

import java.util.UUID;

public record KafkaEventEnvelope<T>(
        UUID eventId,
        String eventType,
        String schemaVersion,
        String occurredAt,
        String producer,
        String correlationId,
        UUID aggregateId,
        T payload) {
}
