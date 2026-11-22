package com.prestigeplanner.event.dto.response;

import com.prestigeplanner.event.entity.EventStatus;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record ObligationsResponse(boolean clear, List<Blocker> blockers) {
    public record Blocker(String source, String code, String message, int count, List<Item> items) {}

    public record Item(UUID id, String title, EventStatus status, Instant endDate) {}
}
