package com.prestigeplanner.payment.unit;

import com.prestigeplanner.payment.config.PayOsWebhookHealthIndicator;
import com.prestigeplanner.payment.provider.PayOsWebhookRegistrar;
import org.junit.jupiter.api.Test;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.Status;
import org.springframework.mock.env.MockEnvironment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PayOsWebhookHealthIndicatorTest {
    private final PayOsWebhookRegistrar registrar = mock(PayOsWebhookRegistrar.class);

    @Test
    void aFailedRegistrationTakesReadinessDownInProduction() {
        when(registrar.registration()).thenReturn(new PayOsWebhookRegistrar.Registration(
                PayOsWebhookRegistrar.Status.FAILED, "https://bad.example.test/webhook",
                "PayOS rejected the callback URL", null));
        MockEnvironment prod = new MockEnvironment();
        prod.setActiveProfiles("prod");

        Health health = new PayOsWebhookHealthIndicator(registrar, prod).health();

        assertThat(health.getStatus()).isEqualTo(Status.DOWN);
        assertThat(health.getDetails()).containsEntry("status", "FAILED");
        assertThat(health.getDetails()).containsEntry("error", "PayOS rejected the callback URL");
    }

    @Test
    void aFailedRegistrationDoesNotBlockLocalDevelopment() {
        when(registrar.registration()).thenReturn(new PayOsWebhookRegistrar.Registration(
                PayOsWebhookRegistrar.Status.FAILED, "http://localhost:8080/webhook", "tunnel down", null));

        Health health = new PayOsWebhookHealthIndicator(registrar, new MockEnvironment()).health();

        assertThat(health.getStatus()).isEqualTo(Status.UP);
        assertThat(health.getDetails()).containsEntry("status", "FAILED");
    }

    @Test
    void aSuccessfulRegistrationIsUp() {
        when(registrar.registration()).thenReturn(new PayOsWebhookRegistrar.Registration(
                PayOsWebhookRegistrar.Status.REGISTERED, "https://example.test/webhook", null,
                java.time.Instant.now()));

        Health health = new PayOsWebhookHealthIndicator(registrar, new MockEnvironment()).health();

        assertThat(health.getStatus()).isEqualTo(Status.UP);
        assertThat(health.getDetails()).containsEntry("status", "REGISTERED");
    }

    @Test
    void anUnconfiguredUrlIsVisibleButNotFatal() {
        when(registrar.registration()).thenReturn(new PayOsWebhookRegistrar.Registration(
                PayOsWebhookRegistrar.Status.NOT_CONFIGURED, null, null, null));

        Health health = new PayOsWebhookHealthIndicator(registrar, new MockEnvironment()).health();

        assertThat(health.getStatus()).isEqualTo(Status.UP);
        assertThat(health.getDetails()).containsEntry("status", "NOT_CONFIGURED");
        assertThat(health.getDetails()).containsKey("note");
    }
}
