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
public class OrderRegistrationReportRowResponse {
    private UUID registrationId;

    private UUID attendeeId;

    private String attendeeName;

    private String attendeeEmail;

    private String status;

    private BigDecimal totalAmount;

    private BigDecimal finalAmount;

    private Instant createdAt;
}
