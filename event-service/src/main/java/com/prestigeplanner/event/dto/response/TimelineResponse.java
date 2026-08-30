package com.prestigeplanner.event.dto.response;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.UUID;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class TimelineResponse {
    private UUID id, eventId;
    private String title, description, status, assignee, priority;
    private Instant dueDate, createdAt, updatedAt;
    private Integer progress, sortOrder;
}
