package com.prestigeplanner.auth.kafka.event;

import java.util.UUID;

public record UserRoleChangedEvent(UUID userId, String role, String fullName) {
}
