package com.prestigeplanner.event.dto.response;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.UUID;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class EventMetricResponse {
    private UUID eventId;
    private long pageViews, ticketClicks, checkoutCount, completedCount, checkedInCount;
}
