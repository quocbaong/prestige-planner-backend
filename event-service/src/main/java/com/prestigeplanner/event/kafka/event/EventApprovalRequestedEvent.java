package com.prestigeplanner.event.kafka.event;

import java.util.UUID;

public record EventApprovalRequestedEvent(UUID eventId, UUID organizerId) {
}
