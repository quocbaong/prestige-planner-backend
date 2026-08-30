package com.prestigeplanner.event.service.impl;

import com.prestigeplanner.event.dto.response.EventMetricResponse;
import com.prestigeplanner.event.service.*;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
@RequiredArgsConstructor
public class EventMetricsServiceImpl implements EventMetricsService {
    private final EventApplicationService events;

    @Override
    public EventMetricResponse find(UUID eventId, UUID owner) {
        return events.metric(eventId, owner);
    }
}
