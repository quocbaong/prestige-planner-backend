package com.prestigeplanner.event.dto.response;

import com.fasterxml.jackson.databind.JsonNode;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.UUID;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class VenueResponse {
    private UUID id;
    private String name, address, city, imageUrl, blueprintUrl;
    private Integer capacity;
    private JsonNode seatMap;
    private Instant createdAt, updatedAt;
}
