package com.prestigeplanner.event.kafka.event;

import java.util.UUID;

public record EventApprovedEvent(UUID eventId, UUID organizerId, String title) {
    public EventApprovedEvent(UUID eventId, UUID organizerId) {
        this(eventId, organizerId, null);
    }
}
