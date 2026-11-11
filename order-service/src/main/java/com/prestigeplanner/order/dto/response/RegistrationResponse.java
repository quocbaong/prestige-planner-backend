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
public class RegistrationResponse {
    private UUID id;
    private String orderNumber;


    private UUID eventId;

    private String eventTitle;

    private UUID attendeeId;

    private String attendeeName;

    private String attendeeEmail;

    private String status;

    private BigDecimal totalAmount;

    private BigDecimal finalAmount;

    private Instant createdAt;

    public RegistrationResponse(
            UUID id,
            UUID eventId,
            String eventTitle,
            UUID attendeeId,
            String attendeeName,
            String attendeeEmail,
            String status,
            BigDecimal totalAmount,
            BigDecimal finalAmount,
            Instant createdAt) {
        this(id, null, eventId, eventTitle, attendeeId, attendeeName, attendeeEmail, status, totalAmount, finalAmount, createdAt);
    }
}
