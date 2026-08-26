package com.prestigeplanner.notification.dto.email;

public record OtpEmailPayload(String title, String message, String otp, Number expiryMinutes) {
}
