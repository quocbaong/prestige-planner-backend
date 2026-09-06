package com.prestigeplanner.event.dto.request;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class EventFilterRequest {
    private String search, category, status, city;
    private Instant startDateFrom, startDateTo, endDateFrom;
    private Boolean isFeatured;
}
