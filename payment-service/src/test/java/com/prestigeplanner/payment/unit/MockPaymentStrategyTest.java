package com.prestigeplanner.payment.unit;

import com.prestigeplanner.payment.provider.MockPaymentStrategy;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;

class MockPaymentStrategyTest {
    @Test
    void preservesExistingSandboxResult() {
        UUID registrationId = UUID.randomUUID();
        var result = new MockPaymentStrategy("https://gateway.example/").authorize(registrationId, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), BigDecimal.TEN, "ticket");
        assertThat(result.paymentId()).startsWith("MOCK-").hasSize(13);
        assertThat(result.status()).isEqualTo("PENDING");
        assertThat(result.paymentUrl()).isEqualTo("https://gateway.example/api/v1/test/payment-mock-ui?regId=" + registrationId);
        assertThat(result.message()).isEqualTo("Redirect to mock payment gateway");
    }
}
