package com.prestigeplanner.event.dto.request;

import java.time.Instant;

public record ChecklistItemRequest(
        String title, String note, Instant dueDate, Boolean completed, Integer sortOrder) {

    public record Create(String title, String note, Instant dueDate, Integer sortOrder) {}
}
