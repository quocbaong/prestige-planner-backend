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
public class TicketTypeResponse {
    private UUID id;

    private UUID eventId;

    private String name;

    private String description;

    private BigDecimal price;

    private Integer totalQuantity;

    private Integer soldQuantity;

    private Integer maxPerOrder;

    private Instant saleStartDate;

    private Instant saleEndDate;

    private Boolean isActive;

    private Instant createdAt;

    private Instant updatedAt;
}
