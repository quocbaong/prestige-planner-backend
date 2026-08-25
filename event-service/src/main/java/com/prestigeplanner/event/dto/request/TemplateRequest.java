package com.prestigeplanner.event.dto.request;

import com.fasterxml.jackson.databind.JsonNode;

import jakarta.validation.constraints.NotBlank;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class TemplateRequest {
    @NotBlank private String name;
    private String description, category, venue, address, city, bannerUrl;
    private List<String> tags;
    private JsonNode ticketTypes, schedules, timelines;
}
