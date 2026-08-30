package com.prestigeplanner.ticket.repository;

public interface TicketMetricProjection {
    long getActive();
    long getChecked();
    long getCancelled();
    long getTotalCapacity();
    long getTypeSold();
    long getTicketTypeCount();
    long getQrIssued();
}
