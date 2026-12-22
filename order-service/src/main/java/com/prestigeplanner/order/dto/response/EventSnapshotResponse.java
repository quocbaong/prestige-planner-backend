package com.prestigeplanner.order.dto.response;

import com.fasterxml.jackson.databind.JsonNode;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class EventSnapshotResponse {
    private UUID eventId;

    private UUID organizerId;

    private String title;

    private String slug;

    private String status;

    private String address;

    private Boolean isSalesActive;

    private Instant startDate;

    private Instant endDate;

    private String venue;

    private String category;

    private String bannerUrl;

    private Instant registrationDeadline;

    private Integer maxAttendees;

    private UUID venueId;

    private JsonNode seatMap;
}
