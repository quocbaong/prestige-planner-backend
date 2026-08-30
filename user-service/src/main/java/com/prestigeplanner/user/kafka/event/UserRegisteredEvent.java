package com.prestigeplanner.user.kafka.event;

import java.util.UUID;

public record UserRegisteredEvent(
        UUID userId,
        String email,
        String role,
        String fullName,
        String companyName,
        boolean isVerified) {
}
