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

    /**
     * On a cold start (deploy, server reboot) compose stops the gateway before payment-service is ready, so
     * PayOS cannot reach the callback URL and the one attempt at startup fails. Readiness is DOWN while the
     * registration has failed, so without another attempt the service never becomes ready again.
     */
    @Test
    void retriesAFailedRegistrationUntilPayOsAcceptsIt() {
        String url = "https://example.test/api/v1/payments/webhooks/PAYOS";
        org.mockito.Mockito.doThrow(new IllegalStateException("Webhook url invalid"))
                .doNothing()
                .when(payos).confirmWebhook(url);
        PayOsWebhookRegistrar registrar = new PayOsWebhookRegistrar(payos, url);

        registrar.register();
        assertThat(registrar.registration().status()).isEqualTo(PayOsWebhookRegistrar.Status.FAILED);

        registrar.retryIfFailed();

        assertThat(registrar.registration().status()).isEqualTo(PayOsWebhookRegistrar.Status.REGISTERED);
        assertThat(registrar.registration().error()).isNull();
    }

    @Test
    void doesNotCallPayOsAgainOnceRegisteredOrWhenNothingIsConfigured() {
        PayOsWebhookRegistrar registered = new PayOsWebhookRegistrar(payos, "https://example.test/webhook");
        registered.register();
        registered.retryIfFailed();
        verify(payos, org.mockito.Mockito.times(1)).confirmWebhook("https://example.test/webhook");

        PayOsWebhookRegistrar unconfigured = new PayOsWebhookRegistrar(payos, "");
        unconfigured.register();
        unconfigured.retryIfFailed();
        assertThat(unconfigured.registration().status())
                .isEqualTo(PayOsWebhookRegistrar.Status.NOT_CONFIGURED);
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
