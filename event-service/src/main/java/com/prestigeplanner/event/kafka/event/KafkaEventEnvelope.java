package com.prestigeplanner.event.kafka.event;

import java.util.UUID;

public record KafkaEventEnvelope<T>(
        UUID eventId,
        String eventType,
        int eventVersion,
        String schemaVersion,
        UUID aggregateId,
        String aggregateType,
        String occurredAt,
        String producer,
        String correlationId,
        String causationId,
        Object userId,
        Object organizationId,
        T payload) {
}
