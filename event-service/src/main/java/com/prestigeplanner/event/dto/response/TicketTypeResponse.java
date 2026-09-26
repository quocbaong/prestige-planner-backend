package com.prestigeplanner.event.dto.response;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class TicketTypeResponse {
    private UUID id;
    private String name, description;
    private BigDecimal price;
    private Integer totalQuantity, soldQuantity, maxPerOrder;
    private Instant saleStartDate, saleEndDate;
    private Boolean isActive;
}
