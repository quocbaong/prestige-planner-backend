package com.prestigeplanner.ticket.controller;

import com.prestigeplanner.ticket.config.Identity;
import com.prestigeplanner.ticket.dto.response.TicketMetricResponse;
import com.prestigeplanner.ticket.dto.response.TicketReportResponse;
import com.prestigeplanner.ticket.service.TicketReportService;

import lombok.RequiredArgsConstructor;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@ConditionalOnProperty(name = "prestigeplanner.ticket.persistence-enabled", havingValue = "true")
@RequiredArgsConstructor
public class TicketReportController {
    private final TicketReportService service;

    @GetMapping("/api/v1/organizer/events/{eventId}/ticket-metrics")
    public TicketMetricResponse metrics(@PathVariable UUID eventId, Authentication authentication) {
        return service.metrics(eventId, Identity.user(authentication));
    }

    @GetMapping("/api/v1/organizer/events/{eventId}/ticket-report")
    public TicketReportResponse report(@PathVariable UUID eventId, Authentication authentication) {
        return service.report(eventId, Identity.user(authentication));
    }
}
