package com.prestigeplanner.payment.dto.response;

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
public class EscrowHoldResponse {
    private UUID id;
    private UUID registrationId;
    private UUID organizerId;
    private String purpose;
    private String payeeType;
    private UUID vendorId;
    private String bookingId;
    private UUID eventId;
    private String eventTitle;
    private String eventStatus;
    private Instant eventEndDate;
    private boolean releaseEligible;
    private String releaseBlockedReason;
    private BigDecimal amount;
    private BigDecimal consumedAmount;
    private BigDecimal feeAmount;
    private BigDecimal netAmount;
    private String status;
    private Instant heldAt;
    private Instant releasedAt;
    private Instant updatedAt;
}
