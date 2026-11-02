package com.prestigeplanner.order.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * One row of the admin refund queue, joined with the registration it belongs to so an operator does
 * not have to make a second lookup before acting on it.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RefundRequestResponse {
    private UUID id;

    private UUID registrationId;

    private UUID eventId;

    private UUID attendeeId;

    private String attendeeName;

    private String attendeeEmail;

    private String registrationStatus;

    private BigDecimal amount;

    private String reason;

    private String status;

    private Instant createdAt;

    private Instant resolvedAt;

    private UUID resolvedBy;

    private String resolutionNote;
}
