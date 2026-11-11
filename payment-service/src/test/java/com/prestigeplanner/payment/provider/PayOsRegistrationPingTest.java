package com.prestigeplanner.payment.provider;

import org.junit.jupiter.api.Test;
import vn.payos.model.webhooks.WebhookData;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

/** PayOS probes the webhook URL with a signed body that carries no transaction. */
class PayOsRegistrationPingTest {

    @Test
    void aSignedSampleWithoutATransactionTimeIsAProbe() {
        assertThat(PayOsPaymentStrategy.registrationPing(new WebhookData())).isTrue();

        WebhookData sample = new WebhookData();
        sample.setOrderCode(123L);
        sample.setAmount(3000L);
        sample.setReference("TF230204212323");
        assertThat(PayOsPaymentStrategy.registrationPing(sample)).isTrue();
    }

    @Test
    void aRealDeliveryIsNotAProbe() {
        WebhookData payment = new WebhookData();
        payment.setOrderCode(123456L);
        payment.setAmount(5000L);
        payment.setTransactionDateTime(Instant.now().toString());

        assertThat(PayOsPaymentStrategy.registrationPing(payment)).isFalse();
    }

    @Test
    void parsesBothIsoAndPayOsLocalTransactionTimes() {
        Instant expected = Instant.parse("2023-02-04T11:25:00Z");

        assertThat(PayOsPaymentStrategy.parseTransactionTime("2023-02-04 18:25:00")).isEqualTo(expected);
        assertThat(PayOsPaymentStrategy.parseTransactionTime("2023-02-04T18:25:00+07:00")).isEqualTo(expected);
        assertThat(PayOsPaymentStrategy.parseTransactionTime("not-a-time")).isNull();
    }
}
