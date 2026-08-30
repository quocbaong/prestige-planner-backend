package com.prestigeplanner.event.kafka.event;

import java.util.UUID;

public record EventPublishedEvent(UUID eventId, UUID organizerId) {
}
