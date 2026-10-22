package com.prestigeplanner.payment.provider;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;

@Component
public class MockPaymentStrategy implements PaymentProvider {
    private static final ObjectMapper JSON = new ObjectMapper();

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

    /**
     * The sandbox has no shared secret, so there is nothing here to verify and any body is accepted --
     * but the delivery still has to name the payment it pays. {@code orderCode} is that name: without
     * it the service cannot tell which authorisation the money belongs to, and a sandbox webhook could
     * never complete a booking.
     *
     * <p>The event id is derived from the body, so a webhook delivered twice still collapses into one
     * event. This is precisely why this provider must never be reachable in production -- an
     * unauthenticated caller could post a body and have money recorded as arrived. The port cannot
     * express "I do not verify"; it can only make the limitation impossible to miss, which is what this
     * comment is for.
     */
    @Override
    public WebhookVerification verifyWebhook(String rawBody, Map<String, String> headers) {
        String body = rawBody == null ? "" : rawBody;
        try {
            JsonNode json = JSON.readTree(body);
            String orderCode = json.path("orderCode").asText(null);
            if (orderCode == null || orderCode.isBlank())
                return WebhookVerification.invalid("MOCK: webhook body names no orderCode");
            JsonNode amount = json.path("amount");
            return WebhookVerification.valid(
                    "MOCK-" + UUID.nameUUIDFromBytes(body.getBytes(StandardCharsets.UTF_8)),
                    orderCode,
                    amount.isMissingNode() || amount.isNull() ? null : new BigDecimal(amount.asText()),
                    WebhookVerification.PAID);
        } catch (Exception unreadable) {
            return WebhookVerification.invalid("MOCK: " + unreadable);
        }
    }

    private static String normalize(String value) {
        if (value == null || value.isBlank()) return "http://localhost:8080";
        return value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
    }
}
