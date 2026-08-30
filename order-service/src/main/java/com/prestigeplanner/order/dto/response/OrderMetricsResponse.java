package com.prestigeplanner.order.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class OrderMetricsResponse {
    private UUID eventId;

    private String owner;

    private long registrationCount;

    private long attendeeCount;

    private long confirmedCount;

    private long pendingCount;

    private long cancelledCount;

    private long refundedCount;

    private long ticketQuantity;

    private BigDecimal completedAmount;

    private BigDecimal averageOrderValue;

    private double completionRate;
}
