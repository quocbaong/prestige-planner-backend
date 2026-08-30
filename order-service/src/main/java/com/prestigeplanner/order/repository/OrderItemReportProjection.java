package com.prestigeplanner.order.repository;

import java.math.BigDecimal;
import java.util.UUID;

public interface OrderItemReportProjection {
    UUID getTicketTypeId();
    long getQuantity();
    BigDecimal getUnitPrice();
    BigDecimal getAmount();
}
