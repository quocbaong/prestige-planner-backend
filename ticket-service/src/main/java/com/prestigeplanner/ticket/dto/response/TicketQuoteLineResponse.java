package com.prestigeplanner.ticket.dto.response;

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
public class TicketQuoteLineResponse {
    private UUID ticketTypeId;

    private String name;

    private BigDecimal price;

    private Integer maxPerOrder;

    private Integer availableQuantity;

    private Boolean active;
}
