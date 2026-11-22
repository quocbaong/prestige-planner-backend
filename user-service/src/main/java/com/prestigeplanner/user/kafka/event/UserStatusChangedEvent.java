package com.prestigeplanner.user.kafka.event;

import java.util.UUID;

public record UserStatusChangedEvent(UUID userId, String status) {
}
