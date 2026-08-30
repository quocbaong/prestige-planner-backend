package com.prestigeplanner.event.dto.request;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.List;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class UpdateEventRequest {
    public String title,
            description,
            shortDesc,
            venue,
            address,
            city,
            bannerUrl,
            thumbnailUrl,
            timezone,
            category;
    private Double latitude, longitude;
    private Instant startDate, endDate, registrationDeadline;
    private Integer maxAttendees;
    private List<String> tags;
}
