package com.prestigeplanner.gateway.unit;

import org.junit.jupiter.api.Test;
import java.nio.file.Files;
import java.nio.file.Path;
import static org.assertj.core.api.Assertions.assertThat;

class GatewayPaymentRoutingTest {
    @Test
    void paymentFinanceRouteIsDisabledByDefault() throws Exception {
        String yaml = Files.readString(Path.of("src/main/resources/application.yml"));
        assertThat(yaml).contains("id: payment-service-organizer-finance", "enabled: ${ROUTE_PAYMENT_FINANCE_ENABLED:false}",
                "target: ${PAYMENT_SERVICE_URL:http://localhost:8086}", "id: payment-service-admin-finance",
                "id: payment-service-vendor-finance");
        assertThat(yaml).contains("path: /api/v1/organizer/finance/**", "path: /api/v1/vendor/finance/**");
        assertThat(yaml.replace("\r\n", "\n")).contains("""
                      - id: payment-service-vendor-finance
                        path: /api/v1/vendor/finance/**
                        target: ${PAYMENT_SERVICE_URL:http://localhost:8086}
                        enabled: ${ROUTE_PAYMENT_FINANCE_ENABLED:false}
                        order: 6
                """);
    }

    /** The sandbox gateway and its page are gone; no route may resurrect a way to settle without PayOS. */
    @Test
    void mockPaymentUiIsNotExposedAtAll() throws Exception {
        String yaml = Files.readString(Path.of("src/main/resources/application.yml"));
        assertThat(yaml).doesNotContain(
                "payment-service-mock-ui",
                "payment-mock-ui",
                "ROUTE_PAYMENT_MOCK_ENABLED");

        String compose = Files.readString(Path.of("../docker-compose.yml"));
        assertThat(compose).doesNotContain(
                "ROUTE_PAYMENT_MOCK_ENABLED",
                "PAYMENT_MOCK_PUBLIC_URL");
    }

    /** Chặng 6: PayOS calls the webhook on the gateway, so the path needs its own gated route. */
    @Test
    void paymentWebhookRouteIsGatedAndEnabledOnTheLocalStack() throws Exception {
        String yaml = Files.readString(Path.of("src/main/resources/application.yml"));
        assertThat(yaml).contains(
                "id: payment-service-webhooks",
                "path: /api/v1/payments/webhooks/**",
                "target: ${PAYMENT_SERVICE_URL:http://localhost:8086}",
                "enabled: ${ROUTE_PAYMENT_WEBHOOK_ENABLED:true}");

        String compose = Files.readString(Path.of("../docker-compose.yml"));
        assertThat(compose).contains("ROUTE_PAYMENT_WEBHOOK_ENABLED: ${ROUTE_PAYMENT_WEBHOOK_ENABLED:-true}");
    }
}

