package com.prestigeplanner.ticket.repository;

import java.util.UUID;

public interface TicketLookupProjection {
    UUID getId();
    UUID getEventId();
    String getStatus();
}
