package com.prestigeplanner.ticket.dto.response;

import java.time.Instant;
import java.util.UUID;

public record CheckInResultResponse(UUID ticketId, UUID eventId, String ticketCode,
        String holderName, String ticketTypeName, String status, Instant checkedInAt,
        String seatKey, String seatLabel) {
    public CheckInResultResponse(UUID ticketId, UUID eventId, String ticketCode,
            String holderName, String ticketTypeName, String status, Instant checkedInAt) {
        this(ticketId, eventId, ticketCode, holderName, ticketTypeName, status, checkedInAt, null, null);
    }
}
