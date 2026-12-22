package com.prestigeplanner.event.dto.request;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.constraints.Positive;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class VenueRequest {
    private String name, address, city, imageUrl, blueprintUrl;
    @Positive private Integer capacity;
    private JsonNode seatMap;

    public VenueRequest(String name, String address, String city, String imageUrl, Integer capacity) {
        this(name, address, city, imageUrl, null, capacity, null);
    }
}
