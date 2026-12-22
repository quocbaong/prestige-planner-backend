package com.prestigeplanner.ticket.dto.response;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record TicketReportRowResponse(
        UUID id, String ticketCode, String ticketTypeName, BigDecimal ticketPrice, String status,
        String qrCodeToken, String qrImageUrl, Instant checkedInAt, String holderName,
        String holderEmail, UUID registrationId, String seatKey, String seatLabel) {
    public TicketReportRowResponse(
            UUID id, String ticketCode, String ticketTypeName, BigDecimal ticketPrice, String status,
            String qrCodeToken, String qrImageUrl, Instant checkedInAt, String holderName,
            String holderEmail, UUID registrationId) {
        this(id, ticketCode, ticketTypeName, ticketPrice, status, qrCodeToken, qrImageUrl,
                checkedInAt, holderName, holderEmail, registrationId, null, null);
    }
}
