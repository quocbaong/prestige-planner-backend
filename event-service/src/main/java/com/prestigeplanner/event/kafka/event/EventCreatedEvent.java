package com.prestigeplanner.event.kafka.event;

import java.util.UUID;

public record EventCreatedEvent(UUID eventId, UUID organizerId) {
}
