package com.prestigeplanner.event.service;

import com.prestigeplanner.event.dto.response.EventMetricResponse;

import java.util.UUID;

public interface EventMetricsService {
    EventMetricResponse find(UUID eventId, UUID owner);

    /**
     * Bumps one counter for the event, creating the metrics row if it does not exist yet.
     *
     * <p>The column arrives as a raw string because the Kafka consumer maps a message's event type
     * onto it, so it is not part of the HTTP contract and the caller cannot be a client - an
     * unknown column is a programming error, not a 400.
     */
    void increment(UUID eventId, String column);
}
