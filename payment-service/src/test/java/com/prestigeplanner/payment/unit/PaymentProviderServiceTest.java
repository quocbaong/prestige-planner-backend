package com.prestigeplanner.payment.unit;

import com.prestigeplanner.payment.provider.PaymentAuthorization;
import com.prestigeplanner.payment.provider.PaymentProvider;
import com.prestigeplanner.payment.provider.PaymentProviderService;
import com.prestigeplanner.payment.provider.WebhookVerification;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The routing seam, which is the only place that has to know how providers are found.
 *
 * <p>This is what makes the port worth having, tested rather than asserted: a gateway the service has
 * never heard of is routed to the moment it is a bean whose {@code providerName()} matches. No registry,
 * no enum, no switch to extend.
 */
class PaymentProviderServiceTest {

    @Test
    void routesToAProviderTheServiceHasNeverHeardOf() {
        PaymentProviderService providers = new PaymentProviderService(
                List.of(new StubProvider("TESTGW"), new StubProvider("THIRD")));

        PaymentAuthorization result = providers.authorize("third", UUID.randomUUID(), null, null, null,
                BigDecimal.TEN, "anything");

        assertThat(result.paymentId()).isEqualTo("THIRD-OK");
    }

    @Test
    void refusesANameNoProviderAnswersTo() {
        PaymentProviderService providers = new PaymentProviderService(List.of(new StubProvider("TESTGW")));

        assertThatThrownBy(() -> providers.authorize("PAYOS", UUID.randomUUID(), null, null, null,
                BigDecimal.TEN, "anything"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("PAYOS");
    }

    /**
     * The case the removed fallback used to swallow. A caller that names nothing must not be routed to a
     * provider it did not name, because that is a payment URL for money that will never arrive.
     */
    @Test
    void refusesAProviderThatWasNotNamedAtAll() {
        PaymentProviderService providers = new PaymentProviderService(List.of(new StubProvider("TESTGW")));

        assertThatThrownBy(() -> providers.authorize(null, UUID.randomUUID(), null, null, null,
                BigDecimal.TEN, "anything"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private record StubProvider(String name) implements PaymentProvider {
        @Override
        public PaymentAuthorization authorize(UUID registrationId, UUID userId, UUID eventId, UUID organizerId,
                                              BigDecimal amount, String description) {
            return new PaymentAuthorization(name + "-OK", "PENDING", "https://example/" + name, "stub");
        }

        @Override
        public WebhookVerification verifyWebhook(String rawBody, Map<String, String> headers) {
            return WebhookVerification.invalid("a stub gateway has nothing to verify against");
        }

        @Override
        public java.util.Optional<com.prestigeplanner.payment.provider.PaymentProvider.Snapshot> inspect(String providerOrderCode) {
            return java.util.Optional.empty();
        }

        @Override
        public String providerName() {
            return name;
        }
    }
}
