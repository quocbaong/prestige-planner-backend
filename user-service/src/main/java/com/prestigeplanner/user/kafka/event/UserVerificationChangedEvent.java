package com.prestigeplanner.user.kafka.event;

import java.util.UUID;

public record UserVerificationChangedEvent(UUID userId, boolean isVerified) {
}
