package com.prestigeplanner.event.dto.request;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class TimelineRequest {
    private String title, description, status, assignee, priority;
    private Instant dueDate;

    @Min(0)
    @Max(100)
    private Integer progress;

    private Integer sortOrder;
}
