package com.prestigeplanner.user.kafka.event;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.UUID;

public record KafkaEventEnvelope(
        UUID eventId,
        String eventType,
        String schemaVersion,
        String occurredAt,
        String producer,
        String correlationId,
        UUID aggregateId,
        JsonNode payload) {
}
