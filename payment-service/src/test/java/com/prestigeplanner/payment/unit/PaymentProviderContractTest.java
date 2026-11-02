package com.prestigeplanner.payment.unit;

import com.prestigeplanner.payment.provider.PaymentProvider;
import com.prestigeplanner.payment.provider.WebhookVerification;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * What every payment provider must do, whatever gateway it talks to.
 *
 * <p>This is what makes the port worth having: a third gateway is finished when it has one subclass of
 * this class and nothing else in the package was touched. The cases guarded by {@link #signsWebhooks()}
 * are the ones a gateway with no shared secret cannot satisfy — declared exempt rather than left to pass
 * quietly.
 */
abstract class PaymentProviderContractTest {

    protected abstract PaymentProvider provider();

    /** The one name the provider factory is allowed to match this provider on. */
    protected abstract String expectedProviderName();

    /** False only for a sandbox provider that has no secret to sign with. */
    protected boolean signsWebhooks() {
        return true;
    }

    /** A body the real gateway could have sent, carrying a signature that is not the right one. */
    protected String bodyWithTamperedSignature() {
        throw new UnsupportedOperationException("only a provider that signs its webhooks needs this");
    }

    @Test
    void answersToTheNameTheFactoryMatchesOn() {
        assertThat(provider().providerName()).isEqualTo(expectedProviderName());
    }

    /**
     * The webhook endpoint is reachable by anyone on the internet, so the port must answer garbage with a
     * refusal. A provider that throws would turn a forged webhook into a 500, which is both a worse signal
     * and, in a service that answers 4xx and 5xx differently, a way to probe the deployment.
     */
    @Test
    void returnsAVerdictInsteadOfThrowingOnInputItCannotUse() {
        for (String body : new String[] {null, "", "   ", "not json at all", "{}", "[]", "{\"data\":null}"}) {
            WebhookVerification verdict = provider().verifyWebhook(body, Map.of());
            assertThat(verdict).as("body=%s", body).isNotNull();
            if (!verdict.valid()) {
                assertThat(verdict.failureReason()).as("body=%s", body).isNotBlank();
                assertThat(verdict.orderCode()).as("body=%s", body).isNull();
            }
        }
    }

    @Test
    void refusesAWebhookWhoseSignatureIsNotTheOneTheGatewayWouldHaveSent() {
        assumeTrue(signsWebhooks(), "this gateway has no shared secret, so it has nothing to check");
        WebhookVerification verdict = provider().verifyWebhook(bodyWithTamperedSignature(), Map.of());
        assertThat(verdict.valid()).isFalse();
        assertThat(verdict.failureReason()).isNotBlank();
        assertThat(verdict.orderCode()).isNull();
        assertThat(verdict.providerEventId()).isNull();
    }
}
