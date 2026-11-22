package com.prestigeplanner.user.notification;

import java.util.UUID;

// role is the target role for upgrades and the current role for revocations.
public record NotificationCommandPayload(UUID requestId, UUID userId, String email, String fullName,
        String role, String adminNote, boolean notifyApplicant, boolean notifyAdmins) {}
