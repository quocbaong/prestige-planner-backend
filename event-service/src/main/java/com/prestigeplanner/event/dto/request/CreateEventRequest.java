package com.prestigeplanner.event.dto.request;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.constraints.*;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class CreateEventRequest implements EventPayload {
    @NotBlank private String title;
    @NotBlank private String description;
    private String shortDesc;
    private String venue;
    private String address;
    private String city;
    private String eventFormat;
    private String bannerUrl, thumbnailUrl, timezone;
    private String category;
    private Double latitude, longitude;
    @NotNull private Instant startDate;
    @NotNull private Instant endDate;
    private Instant registrationDeadline;
    @Positive private Integer maxAttendees;
    private List<String> tags;
    private OnlineConfigRequest onlineConfig;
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
