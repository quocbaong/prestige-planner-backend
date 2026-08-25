package com.prestigeplanner.payment.provider;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.UUID;

@Component
public class MockPaymentStrategy implements PaymentProvider {
    private final String publicUrl;

    public MockPaymentStrategy(@Value("${prestigeplanner.payment.mock-public-url:http://localhost:8080}") String publicUrl) {
        this.publicUrl = normalize(publicUrl);
    }

    @Override
    public PaymentAuthorization authorize(UUID registrationId, UUID userId, UUID eventId, UUID organizerId,
                                          BigDecimal amount, String description) {
        return new PaymentAuthorization("MOCK-" + UUID.randomUUID().toString().substring(0, 8),
                "PENDING", publicUrl + "/api/v1/test/payment-mock-ui?regId=" + registrationId,
                "Redirect to mock payment gateway");
    }

    @Override public String providerName() { return "MOCK"; }

    private static String normalize(String value) {
        if (value == null || value.isBlank()) return "http://localhost:8080";
        return value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
    }
}
