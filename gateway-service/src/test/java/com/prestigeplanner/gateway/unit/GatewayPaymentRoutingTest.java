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
                "target: ${PAYMENT_SERVICE_URL:http://localhost:8086}", "id: payment-service-admin-finance");
        assertThat(yaml).contains("path: /api/v1/organizer/finance/**");
    }

    @Test
    void mockPaymentUiHasAnIndependentGatewayRoute() throws Exception {
        String yaml = Files.readString(Path.of("src/main/resources/application.yml"));
        assertThat(yaml).contains(
                "id: payment-service-mock-ui",
                "path: /api/v1/test/payment-mock-ui",
                "enabled: ${ROUTE_PAYMENT_MOCK_ENABLED:false}");

        String compose = Files.readString(Path.of("../docker-compose.yml"));
        assertThat(compose).contains(
                "PAYMENT_SERVICE_URL: http://payment-service:8080",
                "ROUTE_PAYMENT_MOCK_ENABLED: ${ROUTE_PAYMENT_MOCK_ENABLED:-true}");
    }

    /** Chặng 6: PayOS calls the webhook on the gateway, so the path needs its own gated route. */
    @Test
    void paymentWebhookRouteIsGatedAndEnabledOnTheLocalStack() throws Exception {
        String yaml = Files.readString(Path.of("src/main/resources/application.yml"));
        assertThat(yaml).contains(
                "id: payment-service-webhooks",
                "path: /api/v1/payments/webhooks/**",
                "target: ${PAYMENT_SERVICE_URL:http://localhost:8086}",
                "enabled: ${ROUTE_PAYMENT_WEBHOOK_ENABLED:false}");

        String compose = Files.readString(Path.of("../docker-compose.yml"));
        assertThat(compose).contains("ROUTE_PAYMENT_WEBHOOK_ENABLED: ${ROUTE_PAYMENT_WEBHOOK_ENABLED:-true}");
    }
}

