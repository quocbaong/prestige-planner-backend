package com.prestigeplanner.auth.kafka.event;

public record AuthOtpRequestedEvent(
        String email,
        String title,
        String subject,
        String message,
        long expiryMinutes,
        String otpType,
        String generation) {
}
