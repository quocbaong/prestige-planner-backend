package com.prestigeplanner.order;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import java.util.Map;
import static org.assertj.core.api.Assertions.assertThat;

class OrderContractTest {
    @Test void mockPaymentStaysPendingAndUsesCompatibleUrl(){
        UUID id=UUID.randomUUID();
        PaymentAuthorization payment=new MockPaymentProviderAdapter().authorize(id,BigDecimal.TEN,"ticket");
        assertThat(payment.status()).isEqualTo("PENDING");
        assertThat(payment.paymentUrl()).contains("payment-mock-ui").contains(id.toString());
    }

    @Test void mockPaymentUsesConfiguredPublicUrl(){
        UUID id=UUID.randomUUID();
        MockEnvironment environment=new MockEnvironment()
                .withProperty("prestigeplanner.order.payment-mock-public-url","https://demo.example.test/");
        PaymentAuthorization payment=new MockPaymentProviderAdapter(environment).authorize(id,BigDecimal.TEN,"ticket");
        assertThat(payment.paymentUrl()).isEqualTo("https://demo.example.test/api/v1/test/payment-mock-ui?regId="+id);
    }

    @Test void ticketCompatibilityMappingPreservesCheckedInAt(){
        Instant checkedInAt=Instant.parse("2026-08-21T11:00:00Z");
        OrderTicketItem item=OrderApplicationService.ticketItem(Map.of(
                "id",UUID.randomUUID(),"ticketCode","TKT-ABCD1234","ticketTypeName","VIP",
                "ticketPrice","125.50","status","USED","qrCodeToken","QR-token",
                "qrImageUrl","https://res.cloudinary.com/test/image/upload/eventhub/qrcodes/static.png","checkedInAt",checkedInAt.toString()));
        assertThat(item.ticketPrice()).isEqualByComparingTo("125.50");
        assertThat(item.checkedInAt()).isEqualTo(checkedInAt);
    }
}
