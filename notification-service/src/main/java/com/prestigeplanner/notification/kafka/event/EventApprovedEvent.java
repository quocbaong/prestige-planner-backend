package com.prestigeplanner.notification.kafka.event;

import java.util.UUID;

public record EventApprovedEvent(
        UUID eventId,
        UUID organizerId,
        String title,
        String organizerEmail,
        String organizerName) {
}
