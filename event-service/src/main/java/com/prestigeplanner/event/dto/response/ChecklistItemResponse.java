package com.prestigeplanner.event.dto.response;

import java.time.Instant;
import java.util.UUID;

public record ChecklistItemResponse(
        UUID id,
        UUID eventId,
        String title,
        String note,
        Instant dueDate,
        boolean completed,
        int sortOrder,
        Instant createdAt,
        Instant updatedAt) {}
