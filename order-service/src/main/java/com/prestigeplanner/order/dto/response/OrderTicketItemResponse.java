package com.prestigeplanner.order.dto.response;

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
public class OrderTicketItemResponse {
    private UUID id;

    private String ticketCode;

    private String ticketTypeName;

    private BigDecimal ticketPrice;

    private String status;

    private String qrCodeToken;

    private String qrImageUrl;

    private Instant checkedInAt;

    private String holderName;

    private String holderEmail;

    public OrderTicketItemResponse(
            UUID id,
            String ticketCode,
            String ticketTypeName,
            BigDecimal ticketPrice,
            String status,
            String qrCodeToken,
            String qrImageUrl,
            Instant checkedInAt) {
        this(id, ticketCode, ticketTypeName, ticketPrice, status, qrCodeToken, qrImageUrl, checkedInAt, null, null);
    }
}
