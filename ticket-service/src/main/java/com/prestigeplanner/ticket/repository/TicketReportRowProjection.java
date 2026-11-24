package com.prestigeplanner.ticket.repository;

import java.util.UUID;

public interface TicketReportRowProjection extends TicketRowProjection {
    UUID getRegistrationId();
}
