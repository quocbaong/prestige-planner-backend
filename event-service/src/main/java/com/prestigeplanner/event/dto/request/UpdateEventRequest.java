package com.prestigeplanner.event.dto.request;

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
public class UpdateEventRequest implements EventPayload {
    public String title,
            description,
            shortDesc,
            venue,
            address,
            city,
            eventFormat,
            bannerUrl,
            thumbnailUrl,
            timezone,
            category;
    private Double latitude, longitude;
    private Instant startDate, endDate, registrationDeadline;
    private Integer maxAttendees;
    private List<String> tags;
    private OnlineConfigRequest onlineConfig;
    private Long expectedVersion;
    private UUID venueId;
    private JsonNode seatMap;

    public String getShortDesc() {
        if (shortDesc != null && !shortDesc.isBlank()) {
            return shortDesc.trim();
        }
        if (description != null && !description.isBlank()) {
            String trimmed = description.trim();
            return trimmed.length() <= 150 ? trimmed : trimmed.substring(0, 150);
        }
        return null;
    }
}
