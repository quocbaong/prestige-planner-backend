package com.prestigeplanner.event.service;

import com.prestigeplanner.event.dto.response.EventMetricResponse;

import java.util.UUID;

public interface EventMetricsService {
    EventMetricResponse find(UUID eventId, UUID owner);
}
