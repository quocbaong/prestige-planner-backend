package com.prestigeplanner.order.controller;

import com.prestigeplanner.order.config.Identity;
import com.prestigeplanner.order.dto.response.OrderMetricsResponse;
import com.prestigeplanner.order.dto.response.OrderReportResponse;
import com.prestigeplanner.order.service.OrderReportService;

import lombok.RequiredArgsConstructor;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@ConditionalOnProperty(name = "prestigeplanner.order.persistence-enabled", havingValue = "true")
@RequiredArgsConstructor
public class OrderReportController {
    private final OrderReportService service;

    @GetMapping("/api/v1/organizer/events/{eventId}/order-metrics")
    public OrderMetricsResponse metrics(@PathVariable UUID eventId, Authentication authentication) {
        return service.metrics(eventId, Identity.user(authentication));
    }

    @GetMapping("/api/v1/organizer/events/{eventId}/order-report")
    public OrderReportResponse report(@PathVariable UUID eventId, Authentication authentication) {
        return service.report(eventId, Identity.user(authentication));
    }
}
