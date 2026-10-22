package com.prestigeplanner.order.service;

import com.prestigeplanner.order.dto.response.PaymentAuthorizationResponse;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;

@Service
@ConditionalOnProperty(name = "prestigeplanner.order.payment-remote-enabled", havingValue = "true")
public class PaymentServiceProviderAdapter implements PaymentProvider {
    private final RestClient payment;
    private final String token;
    private final String provider;

    public PaymentServiceProviderAdapter(Environment env) {
        this.payment = RestClient.builder().baseUrl(env.getProperty("prestigeplanner.order.payment-service-url", "http://localhost:8086")).build();
        this.token = env.getProperty("prestigeplanner.order.payment-service-token", "local-payment-token");
        // The gateway is a deployment decision, not a code constant: hardcoding MOCK here meant a stack with
        // real PayOS credentials still created sandbox links, so the end-to-end flow could never be proven.
        this.provider = env.getProperty("prestigeplanner.order.payment-provider", "MOCK");
    }

    @Override
    public PaymentAuthorizationResponse authorize(UUID registrationId, BigDecimal amount, String description) {
        return authorize(registrationId, null, null, null, amount, description);
    }

    @Override
    public PaymentAuthorizationResponse authorize(UUID registrationId, UUID userId, UUID eventId, UUID organizerId, BigDecimal amount, String description) {
        Map<String, Object> body = new java.util.HashMap<>();
        body.put("registrationId", registrationId); body.put("amount", amount);
        body.put("description", description == null ? "Ticket purchase" : description); body.put("provider", provider);
        if (userId != null) body.put("userId", userId);
        if (eventId != null) body.put("eventId", eventId);
        if (organizerId != null) body.put("organizerId", organizerId);
        return payment.post().uri("/api/v1/internal/payments/authorize").header("X-Service-Token", token).body(body).retrieve().body(PaymentAuthorizationResponse.class);
    }
}
