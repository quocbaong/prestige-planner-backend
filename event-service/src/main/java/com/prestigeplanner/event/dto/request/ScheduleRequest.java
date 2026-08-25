package com.prestigeplanner.event.dto.request;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class ScheduleRequest {
    private String title, description, speaker, location, icon;
    private Instant startTime, endTime;
    private Integer sortOrder;
}
