package com.prestigeplanner.ticket.service;

import com.prestigeplanner.ticket.dto.response.TicketMetricResponse;
import com.prestigeplanner.ticket.dto.response.TicketReportResponse;

import java.util.UUID;

public interface TicketReportService {
    TicketMetricResponse metrics(UUID eventId, UUID organizerId);

    TicketReportResponse report(UUID eventId, UUID organizerId);
}
