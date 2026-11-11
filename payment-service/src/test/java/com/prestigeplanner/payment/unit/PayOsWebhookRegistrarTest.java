package com.prestigeplanner.payment.unit;

import com.prestigeplanner.payment.provider.PayOsPaymentStrategy;
import com.prestigeplanner.payment.provider.PayOsWebhookRegistrar;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class PayOsWebhookRegistrarTest {
    private final PayOsPaymentStrategy payos = mock(PayOsPaymentStrategy.class);

    @Test
    void recordsASuccessfulRegistration() {
        PayOsWebhookRegistrar registrar =
                new PayOsWebhookRegistrar(payos, "https://example.test/api/v1/payments/webhooks/PAYOS");

        registrar.register();

        verify(payos).confirmWebhook("https://example.test/api/v1/payments/webhooks/PAYOS");
        assertThat(registrar.registration().status())
                .isEqualTo(PayOsWebhookRegistrar.Status.REGISTERED);
        assertThat(registrar.registration().url()).isNotBlank();
        assertThat(registrar.registration().registeredAt()).isNotNull();
        assertThat(registrar.registration().error()).isNull();
    }

    @Test
    void recordsAFailedRegistrationInsteadOfOnlyLoggingIt() {
        org.mockito.Mockito.doThrow(new IllegalStateException("PayOS rejected the callback URL"))
                .when(payos).confirmWebhook("https://bad.example.test/webhook");
        PayOsWebhookRegistrar registrar =
                new PayOsWebhookRegistrar(payos, "https://bad.example.test/webhook");

        registrar.register();

        assertThat(registrar.registration().status())
                .isEqualTo(PayOsWebhookRegistrar.Status.FAILED);
        assertThat(registrar.registration().error()).contains("PayOS rejected the callback URL");
        assertThat(registrar.registration().registeredAt()).isNull();
    }

    @Test
    void recordsThatNoCallbackWasConfigured() {
        PayOsWebhookRegistrar registrar = new PayOsWebhookRegistrar(payos, " ");

        registrar.register();

        assertThat(registrar.registration().status())
                .isEqualTo(PayOsWebhookRegistrar.Status.NOT_CONFIGURED);
        verifyNoInteractions(payos);
    }
}
