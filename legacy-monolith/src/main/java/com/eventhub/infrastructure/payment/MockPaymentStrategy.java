package com.eventhub.infrastructure.payment;

import com.eventhub.web.dto.request.PaymentRequest;
import com.eventhub.web.dto.response.PaymentResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.UUID;

@Component
public class MockPaymentStrategy implements PaymentStrategy {
    private final String publicUrl;

    public MockPaymentStrategy(@Value("${payment.mock-public-url:http://localhost:8080}") String publicUrl) {
        this.publicUrl = normalize(publicUrl);
    }

    @Override
    public PaymentResponse processPayment(PaymentRequest request) {
        // In a real mock, you might redirect to a success/failure page
        // For development, we return a mock success URL
        return PaymentResponse.builder()
                .paymentId("MOCK-" + UUID.randomUUID().toString().substring(0, 8))
                .status("PENDING")
                .paymentUrl(publicUrl + "/api/v1/test/payment-mock-ui?regId=" + request.getRegistrationId())
                .message("Redirect to mock payment gateway")
                .build();
    }

    @Override
    public String getProviderName() {
        return "MOCK";
    }

    private static String normalize(String url) {
        if (url == null || url.isBlank()) return "http://localhost:8080";
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }
}
