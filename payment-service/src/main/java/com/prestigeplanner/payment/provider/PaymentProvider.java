package com.prestigeplanner.payment.provider;

import java.math.BigDecimal;
import java.util.UUID;

/** Provider port. Phase 7 deliberately registers only the sandbox provider. */
public interface PaymentProvider {
    PaymentAuthorization authorize(UUID registrationId, UUID userId, UUID eventId, UUID organizerId,
                                   BigDecimal amount, String description);
    default void capture(UUID registrationId) { }
    String providerName();
}
