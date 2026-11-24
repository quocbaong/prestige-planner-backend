package com.prestigeplanner.ticket.dto.response;

import java.time.Instant;
import java.util.UUID;

public record TicketAccessResponse(
        boolean hasTicket,
        UUID ticketId,
        String ticketCode,
        String status,
        String holderEmail,
        String holderName,
        Instant checkedInAt
) {
    public static TicketAccessResponse notFound() {
        return new TicketAccessResponse(false, null, null, null, null, null, null);
    }
}
