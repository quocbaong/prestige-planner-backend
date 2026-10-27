package com.prestigeplanner.order.service;

import com.prestigeplanner.order.dto.response.PaymentAuthorizationResponse;
import com.prestigeplanner.order.dto.response.PaymentCancellationResponse;

import java.math.BigDecimal;
import java.util.UUID;

public interface PaymentProvider {
    PaymentAuthorizationResponse authorize(
            UUID registrationId, BigDecimal amount, String description);
    default PaymentAuthorizationResponse authorize(UUID registrationId, UUID userId, UUID eventId,
                                                   UUID organizerId, BigDecimal amount, String description) {
        return authorize(registrationId, amount, description);
    }

    /**
     * Closes the gateway link for a registration that order-service has cancelled. A provider that
     * cannot do this is not allowed to pretend it did: the order still cancels, but the caller logs
     * that the link has to die by its own expiry instead.
     */
    default PaymentCancellationResponse cancel(UUID registrationId, String reason) {
        return new PaymentCancellationResponse("SKIPPED", "Payment provider cannot cancel a link");
    }
}
