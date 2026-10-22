package com.prestigeplanner.payment.unit;

import com.prestigeplanner.payment.provider.MockPaymentStrategy;
import com.prestigeplanner.payment.provider.PaymentProvider;
import com.prestigeplanner.payment.provider.WebhookVerification;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * The sandbox provider against the same contract the real one keeps. It declares that it does not sign,
 * which is the honest answer for a gateway with no shared secret — the two signature cases are exempt by
 * declaration, not by quietly passing.
 */
class MockPaymentStrategyTest extends PaymentProviderContractTest {
    private final MockPaymentStrategy mock = new MockPaymentStrategy("https://gateway.example/");

    @Override protected PaymentProvider provider() { return mock; }
    @Override protected String expectedProviderName() { return "MOCK"; }
    @Override protected boolean signsWebhooks() { return false; }

    @Test
    void preservesExistingSandboxResult() {
        UUID registrationId = UUID.randomUUID();
        var result = new MockPaymentStrategy("https://gateway.example/").authorize(registrationId, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), BigDecimal.TEN, "ticket");
        assertThat(result.paymentId()).startsWith("MOCK-").hasSize(13);
        assertThat(result.status()).isEqualTo("PENDING");
        assertThat(result.paymentUrl()).isEqualTo("https://gateway.example/api/v1/test/payment-mock-ui?regId=" + registrationId);
        assertThat(result.message()).isEqualTo("Redirect to mock payment gateway");
    }

    /**
     * The event id has to depend on the body and nothing else. If it were drawn at random, the same
     * webhook delivered twice would look like two events, and the unique index that stops a replay from
     * posting twice would have nothing to catch.
     */
    @Test
    void derivesTheSameEventIdFromTheSameBodyTwice() {
        String body = "{\"orderCode\":123456,\"amount\":5000}";

        assertThat(mock.verifyWebhook(body, Map.of()).providerEventId())
                .isEqualTo(mock.verifyWebhook(body, Map.of()).providerEventId())
                .isNotEqualTo(mock.verifyWebhook("{\"orderCode\":999}", Map.of()).providerEventId());
    }

    /**
     * The delivery has to name the payment it settles. Without the order code the service cannot find the
     * authorisation, so a sandbox webhook that omitted it could never complete a booking -- it would only
     * leave a receipt behind.
     */
    @Test
    void theWebhookNamesThePaymentItSettles() {
        WebhookVerification verdict = mock.verifyWebhook("{\"orderCode\":\"MOCK-ab12cd34\",\"amount\":5000.00}", Map.of());

        assertThat(verdict.valid()).isTrue();
        assertThat(verdict.orderCode()).isEqualTo("MOCK-ab12cd34");
        assertThat(verdict.amount()).isEqualByComparingTo("5000.00");
        assertThat(verdict.status()).isEqualTo(WebhookVerification.PAID);
    }

    @Test
    void aBodyThatNamesNoPaymentIsRefusedRatherThanAcceptedBlindly() {
        WebhookVerification verdict = mock.verifyWebhook("{\"amount\":5000.00}", Map.of());

        assertThat(verdict.valid()).isFalse();
        assertThat(verdict.orderCode()).isNull();
        assertThat(verdict.failureReason()).contains("orderCode");
    }
}
