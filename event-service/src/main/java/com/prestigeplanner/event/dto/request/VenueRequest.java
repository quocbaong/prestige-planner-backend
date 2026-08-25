package com.prestigeplanner.event.dto.request;

import jakarta.validation.constraints.Positive;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class VenueRequest {
    private String name, address, city, imageUrl;
    @Positive private Integer capacity;
}
