package com.prestigeplanner.payment.unit;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.payment.provider.PayOsPaymentStrategy;
import com.prestigeplanner.payment.provider.PaymentProvider;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;

import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * PayOS against the provider contract, plus the replay window, which is this provider's own rule.
 *
 * <p>Nothing here asserts that a <em>correctly</em> signed webhook is accepted. Producing one means
 * reproducing PayOS's canonical signed string, and a test that reimplements the signer agrees with a
 * wrong implementation exactly as readily as with a right one. That direction is proven against the real
 * sandbox, where the gateway itself does the signing.
 */
class PayOsContractTest extends PaymentProviderContractTest {

    private final PayOsPaymentStrategy payos = new PayOsPaymentStrategy(
            "test-client-id", "test-api-key", "test-checksum-key",
            "http://localhost/payment-result?status=success",
            "http://localhost/payment-result?status=cancel",
            604800, 30, new ObjectMapper());

    @Override protected PaymentProvider provider() { return payos; }

    @Override protected String expectedProviderName() { return "PAYOS"; }

    @Override
    protected String bodyWithTamperedSignature() {
        // Shaped like a real PayOS delivery, signed with sixty-four zeroes instead of the right digest.
        return """
                {"code":"00","desc":"success","data":{"orderCode":123456,"amount":5000,\
                "description":"Ticket 123456","accountNumber":"12345678","reference":"FT24000000001",\
                "transactionDateTime":"%s","currency":"VND","paymentLinkId":"link-1","code":"00",\
                "desc":"success"},"signature":"%s"}""".formatted(Instant.now(), "0".repeat(64));
    }

    @Test
    void onlyTreatsTheGatewaysOldSampleAsStaleNotARecentRetry() {
        Instant now = Instant.now();
        Duration window = Duration.ofDays(7);

        assertThat(PayOsPaymentStrategy.stale(now.minus(Duration.ofDays(8)), now, window)).isTrue();
        assertThat(PayOsPaymentStrategy.stale(now.minus(Duration.ofDays(6)), now, window)).isFalse();
    }

    @Test
    void dynamicUrlAppendsRegistrationIdAndEventId() {
        UUID regId = UUID.fromString("00000000-0000-0000-0000-000000000001");
        UUID eventId = UUID.fromString("00000000-0000-0000-0000-000000000002");

        String withQuery = PayOsPaymentStrategy.dynamicUrl("http://localhost/payment-result?status=success", regId, eventId);
        assertThat(withQuery).isEqualTo("http://localhost/payment-result?status=success&registrationId=" + regId + "&eventId=" + eventId);

        String withoutQuery = PayOsPaymentStrategy.dynamicUrl("http://localhost/payment-result", regId, null);
        assertThat(withoutQuery).isEqualTo("http://localhost/payment-result?registrationId=" + regId);

        String alreadyHas = PayOsPaymentStrategy.dynamicUrl("http://localhost/payment-result?registrationId=" + regId, regId, eventId);
        assertThat(alreadyHas).isEqualTo("http://localhost/payment-result?registrationId=" + regId + "&eventId=" + eventId);
    }
}
