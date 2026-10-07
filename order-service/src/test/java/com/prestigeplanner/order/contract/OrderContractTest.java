package com.prestigeplanner.order.contract;

import static org.assertj.core.api.Assertions.assertThat;

import com.prestigeplanner.order.config.*;
import com.prestigeplanner.order.dto.request.*;
import com.prestigeplanner.order.dto.response.*;
import com.prestigeplanner.order.service.*;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

class OrderContractTest {
    @Test
    void mockPaymentStaysPendingAndUsesCompatibleUrl() {
        UUID id = UUID.randomUUID();
        PaymentAuthorizationResponse payment =
                new MockPaymentProviderAdapter().authorize(id, BigDecimal.TEN, "ticket");
        assertThat(payment.getStatus()).isEqualTo("PENDING");
        assertThat(payment.getPaymentUrl()).contains("payment-mock-ui").contains(id.toString());
    }

    @Test
    void mockPaymentUsesConfiguredPublicUrl() {
        UUID id = UUID.randomUUID();
        MockEnvironment environment =
                new MockEnvironment()
                        .withProperty(
                                "prestigeplanner.order.payment-mock-public-url",
                                "https://demo.example.test/");
        PaymentAuthorizationResponse payment =
                new MockPaymentProviderAdapter(environment).authorize(id, BigDecimal.TEN, "ticket");
        assertThat(payment.getPaymentUrl())
                .isEqualTo("https://demo.example.test/api/v1/test/payment-mock-ui?regId=" + id);
    }

    @Test
    void ticketCompatibilityMappingPreservesCheckedInAt() {
        Instant checkedInAt = Instant.parse("2026-08-21T11:00:00Z");
        OrderTicketItemResponse item =
                OrderApplicationService.ticketItem(
                        Map.of(
                                "id",
                                UUID.randomUUID(),
                                "ticketCode",
                                "TKT-ABCD1234",
                                "ticketTypeName",
                                "VIP",
                                "ticketPrice",
                                "125.50",
                                "status",
                                "USED",
                                "qrCodeToken",
                                "QR-token",
                                "qrImageUrl",
                                "https://res.cloudinary.com/test/image/upload/prestigeplanner/qrcodes/static.png",
                                "checkedInAt",
                                checkedInAt.toString()));
        assertThat(item.getTicketPrice()).isEqualByComparingTo("125.50");
        assertThat(item.getCheckedInAt()).isEqualTo(checkedInAt);
    }
}
