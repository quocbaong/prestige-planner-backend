package com.prestigeplanner.order.service;

import com.prestigeplanner.order.dto.response.PaymentAuthorizationResponse;

import java.math.BigDecimal;
import java.util.UUID;

public interface PaymentProvider {
    PaymentAuthorizationResponse authorize(
            UUID registrationId, BigDecimal amount, String description);
    default PaymentAuthorizationResponse authorize(UUID registrationId, UUID userId, UUID eventId,
                                                   UUID organizerId, BigDecimal amount, String description) {
        return authorize(registrationId, amount, description);
    }
    default void capture(UUID registrationId) {}
}
