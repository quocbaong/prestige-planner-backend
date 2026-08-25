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
public class TemplateResponse {
    private UUID id;
    private String name, description, category, venue, address, city, bannerUrl;
    private List<String> tags;
    private JsonNode ticketTypes, schedules, timelines;
    private Instant createdAt;
}
