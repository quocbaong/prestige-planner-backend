package com.prestigeplanner.event.controller;

import com.prestigeplanner.event.config.Identity;
import com.prestigeplanner.event.dto.response.EventMetricResponse;
import com.prestigeplanner.event.service.EventMetricsService;

import lombok.RequiredArgsConstructor;

import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequiredArgsConstructor
public class EventMetricsController {
    private final EventMetricsService metrics;

    @GetMapping("/api/v1/organizer/events/{eventId}/metrics")
    EventMetricResponse find(Authentication a, @PathVariable UUID eventId) {
        return metrics.find(eventId, Identity.user(a));
    }
}
