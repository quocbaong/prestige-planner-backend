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
    private String sort;

    public EventFilterRequest(String search, String category, String status, String city,
            Instant startDateFrom, Instant startDateTo, Instant endDateFrom, Boolean isFeatured) {
        this(search, category, status, city, startDateFrom, startDateTo, endDateFrom, isFeatured, null);
    }
}
