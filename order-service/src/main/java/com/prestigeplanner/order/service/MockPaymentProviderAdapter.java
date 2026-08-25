package com.prestigeplanner.order.service;

import com.prestigeplanner.order.dto.response.PaymentAuthorizationResponse;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.UUID;

@Service
@ConditionalOnProperty(name = "prestigeplanner.order.persistence-enabled", havingValue = "true")
@org.springframework.boot.autoconfigure.condition.ConditionalOnExpression("'${prestigeplanner.order.payment-remote-enabled:false}' != 'true'")
public class MockPaymentProviderAdapter implements PaymentProvider {
    private final String publicUrl;

    public MockPaymentProviderAdapter() {
        this("http://localhost:8080");
    }

    @Autowired
    public MockPaymentProviderAdapter(Environment environment) {
        this(
                environment.getProperty(
                        "prestigeplanner.order.payment-mock-public-url", "http://localhost:8080"));
    }

    private MockPaymentProviderAdapter(String publicUrl) {
        this.publicUrl = normalize(publicUrl);
    }

    @Override
    public PaymentAuthorizationResponse authorize(
            UUID registrationId, BigDecimal amount, String description) {
        return new PaymentAuthorizationResponse(
                "MOCK-" + registrationId.toString().substring(0, 8),
                "PENDING",
                publicUrl + "/api/v1/test/payment-mock-ui?regId=" + registrationId,
                "Redirect to mock payment gateway");
    }

    private static String normalize(String url) {
        if (url == null || url.isBlank()) {
            return "http://localhost:8080";
        }
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }
}
