package com.prestigeplanner.ticket;

import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;

class TicketContractTest {
    @Test void quoteAndTicketItemKeepLegacyFields(){
        UUID type=UUID.randomUUID();
        TicketQuoteRequest request=new TicketQuoteRequest(UUID.randomUUID(),List.of(new TicketLine(type,2)));
        assertThat(request.tickets()).hasSize(1);
        TicketItem item=new TicketItem(UUID.randomUUID(),"TKT-ABCD1234","Standard",BigDecimal.ZERO,"ACTIVE","QR-token","static-image",null);
        assertThat(item.ticketCode()).startsWith("TKT-");
        assertThat(item.qrCodeToken()).isEqualTo("QR-token");
    }
}
