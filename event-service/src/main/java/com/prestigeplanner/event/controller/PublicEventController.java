package com.prestigeplanner.event.controller;

import com.prestigeplanner.event.dto.request.EventFilterRequest;
import com.prestigeplanner.event.dto.response.*;
import com.prestigeplanner.event.service.EventQueryService;

import lombok.RequiredArgsConstructor;

import org.springframework.web.bind.annotation.*;

import java.util.*;

@RestController
@RequiredArgsConstructor
public class PublicEventController {
    private final EventQueryService events;

    @GetMapping("/api/v1/events")
    EventPageResponse page(
            EventFilterRequest f,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return events.page(f, page, size);
    }

    @GetMapping("/api/v1/events/cities")
    List<String> cities() {
        return events.cities();
    }

    @GetMapping("/api/v1/events/featured")
    List<EventSummaryResponse> featured() {
        return events.featured();
    }

    @GetMapping("/api/v1/events/upcoming")
    List<EventSummaryResponse> upcoming() {
        return events.upcoming();
    }

    @GetMapping("/api/v1/events/{id}")
    EventDetailResponse detail(@PathVariable UUID id) {
        return events.detail(id);
    }

    @GetMapping("/api/v1/events/{id}/schedules")
    List<ScheduleResponse> schedules(@PathVariable UUID id) {
        return events.schedules(id);
    }

    @GetMapping("/api/v1/events/{id}/timeline")
    List<TimelineResponse> timelines(@PathVariable UUID id) {
        return events.timelines(id);
    }
}
