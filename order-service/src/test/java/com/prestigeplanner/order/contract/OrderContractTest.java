package com.prestigeplanner.order.contract;

import static org.assertj.core.api.Assertions.assertThat;

import com.prestigeplanner.order.dto.response.OrderTicketItemResponse;
import com.prestigeplanner.order.service.OrderApplicationService;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

class OrderContractTest {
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
