package com.prestigeplanner.event.kafka.event;

import java.util.UUID;

public record EventCancelledEvent(UUID eventId, UUID organizerId, String reason) {
}
