package com.prestigeplanner.event.dto.response;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.UUID;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class ScheduleResponse {
    private UUID id, eventId;
    private String title, description, speaker, location, icon;
    private Instant startTime, endTime, createdAt, updatedAt;
    private Integer sortOrder;
}
