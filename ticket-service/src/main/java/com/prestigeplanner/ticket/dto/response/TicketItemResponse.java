package com.prestigeplanner.ticket.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TicketItemResponse {
    private UUID id;

    private String ticketCode;

    private String ticketTypeName;

    private BigDecimal ticketPrice;

    private String status;

    private String qrCodeToken;

    private String qrImageUrl;

    private Instant checkedInAt;
}
