package com.prestigeplanner.order.repository;

import java.math.BigDecimal;

public interface OrderMetricsProjection {
    long getRegistrationCount();
    long getAttendeeCount();
    long getConfirmedCount();
    long getPendingCount();
    long getCancelledCount();
    long getRefundedCount();
    long getTicketQuantity();
    BigDecimal getCompletedAmount();
}
