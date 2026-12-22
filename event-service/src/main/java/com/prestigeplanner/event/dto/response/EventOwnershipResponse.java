package com.prestigeplanner.event.dto.response;

import com.fasterxml.jackson.databind.JsonNode;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class EventOwnershipResponse {
    private UUID eventId, organizerId;
    private String title,
            slug,
            description,
            shortDesc,
            category,
            status,
            venue,
            address,
            city,
            timezone,
            bannerUrl,
            thumbnailUrl;
    private Double latitude, longitude;
    private Instant startDate, endDate, registrationDeadline, publishedAt;
    private Integer maxAttendees, currentAttendees;
    private Boolean isApproved, isPendingApproval, isSalesActive, isFeatured;
    private Boolean isOnline;
    private UUID venueId;
    private JsonNode seatMap;
    private List<String> tags;
}
