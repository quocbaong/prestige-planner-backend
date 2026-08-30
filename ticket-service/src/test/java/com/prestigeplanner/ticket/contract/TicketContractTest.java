package com.prestigeplanner.ticket.contract;

import static org.assertj.core.api.Assertions.assertThat;

import com.prestigeplanner.ticket.client.*;
import com.prestigeplanner.ticket.config.*;
import com.prestigeplanner.ticket.dto.request.*;
import com.prestigeplanner.ticket.dto.response.*;
import com.prestigeplanner.ticket.qr.*;
import com.prestigeplanner.ticket.service.*;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

class TicketContractTest {
    @Test
    void quoteAndTicketItemResponseKeepLegacyFields() {
        UUID type = UUID.randomUUID();
        TicketQuoteRequest request =
                new TicketQuoteRequest(UUID.randomUUID(), List.of(new TicketLineRequest(type, 2)));
        assertThat(request.getTickets()).hasSize(1);
        TicketItemResponse item =
                new TicketItemResponse(
                        UUID.randomUUID(),
                        "TKT-ABCD1234",
                        "Standard",
                        BigDecimal.ZERO,
                        "ACTIVE",
                        "QR-token",
                        "static-image",
                        null);
        assertThat(item.getTicketCode()).startsWith("TKT-");
        assertThat(item.getQrCodeToken()).isEqualTo("QR-token");
    }
}
