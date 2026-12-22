package com.prestigeplanner.event.dto.response;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Data
@EqualsAndHashCode(callSuper = true)
@NoArgsConstructor
@AllArgsConstructor
public class EventResponse extends EventSummaryResponse {
    private UUID organizerId;
    private String organizerName, organizerEmail, description, address, timezone;
    private Double latitude, longitude;
    private Instant registrationDeadline, updatedAt;
    private Boolean isFeatured;
    private List<String> tags;
    private OnlineConfigResponse onlineConfig;
    private UUID venueId;
    private JsonNode seatMap;
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private Long version;
}
