package com.prestigeplanner.ticket.service.impl;

import com.prestigeplanner.ticket.dto.response.TicketMetricResponse;
import com.prestigeplanner.ticket.dto.response.TicketReportResponse;
import com.prestigeplanner.ticket.service.*;

import lombok.RequiredArgsConstructor;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
@ConditionalOnProperty(name = "prestigeplanner.ticket.persistence-enabled", havingValue = "true")
@RequiredArgsConstructor
public class TicketReportServiceImpl implements TicketReportService {
    private final TicketApplicationService application;

    @Override
    public TicketMetricResponse metrics(UUID eventId, UUID organizerId) {
        return application.metrics(eventId, organizerId);
    }

    @Override
    public TicketReportResponse report(UUID eventId, UUID organizerId) {
        return application.report(eventId, organizerId);
    }
}
