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
public class OrderItemReportRowResponse {
    private UUID ticketTypeId;

    private long quantity;

    private BigDecimal unitPrice;

    private BigDecimal amount;
}
