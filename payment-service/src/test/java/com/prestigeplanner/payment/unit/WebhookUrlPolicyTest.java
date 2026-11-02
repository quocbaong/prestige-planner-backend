package com.prestigeplanner.payment.unit;

import com.prestigeplanner.payment.config.WebhookUrlPolicy;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WebhookUrlPolicyTest {
    @Test
    void acceptsAPublicHttpsCallbackOnTheGatewayRoute() {
        assertThatCode(() -> WebhookUrlPolicy.validateProductionUrl(
                "https://api.example.test/api/v1/payments/webhooks/PAYOS"))
                .doesNotThrowAnyException();
    }

    @Test
    void allowsBlankBecauseTheDashboardCanOwnTheCallback() {
        assertThatCode(() -> WebhookUrlPolicy.validateProductionUrl(" "))
                .doesNotThrowAnyException();
    }

    @Test
    void rejectsPlainHttp() {
        assertThatThrownBy(() -> WebhookUrlPolicy.validateProductionUrl(
                "http://api.example.test/api/v1/payments/webhooks/PAYOS"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("https");
    }

    @Test
    void rejectsLoopbackEvenWhenTheSchemeIsHttps() {
        assertThatThrownBy(() -> WebhookUrlPolicy.validateProductionUrl(
                "https://localhost:8080/api/v1/payments/webhooks/PAYOS"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("loopback");
    }

    @Test
    void rejectsTheWrongGatewayPath() {
        assertThatThrownBy(() -> WebhookUrlPolicy.validateProductionUrl(
                "https://api.example.test/payment-result"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("webhook route");
    }
}
