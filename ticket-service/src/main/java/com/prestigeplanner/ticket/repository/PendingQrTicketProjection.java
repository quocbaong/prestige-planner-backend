package com.prestigeplanner.ticket.repository;

import java.util.UUID;

public interface PendingQrTicketProjection {
    UUID getTicketId();
    UUID getEventId();
    String getTicketCode();
}
