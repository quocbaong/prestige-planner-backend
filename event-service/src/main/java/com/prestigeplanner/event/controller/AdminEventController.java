package com.prestigeplanner.event.controller;

import com.prestigeplanner.event.dto.response.EventResponse;
import com.prestigeplanner.event.service.AdminEventService;
import com.prestigeplanner.event.service.ReviewService;

import lombok.RequiredArgsConstructor;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.*;

@RestController
@RequiredArgsConstructor
public class AdminEventController {
    private final AdminEventService events;
    private final ReviewService reviews;

    @GetMapping("/api/v1/admin/events/organizer-ratings")
    List<Map<String, Object>> organizerRatings() {
        return reviews.summarizeOrganizerRatings();
    }

    @GetMapping("/api/v1/admin/events/event-ratings")
    List<Map<String, Object>> eventRatings() {
        return reviews.summarizeEventRatings();
    }

    @GetMapping("/api/v1/admin/events")
    List<EventResponse> list(@RequestParam(required = false) String status) {
        return events.findAll(status);
    }

    @PostMapping("/api/v1/admin/events/{id}/approve")
    ResponseEntity<Void> approve(@PathVariable UUID id) {
        events.approve(id);
        return ResponseEntity.ok().build();
    }

    @PostMapping("/api/v1/admin/events/{id}/reject")
    ResponseEntity<Void> reject(@PathVariable UUID id) {
        events.reject(id);
        return ResponseEntity.ok().build();
    }

    @PostMapping("/api/v1/admin/events/{id}/suspend")
    ResponseEntity<Void> suspend(@PathVariable UUID id) {
        events.suspend(id);
        return ResponseEntity.ok().build();
    }

    @PostMapping("/api/v1/admin/events/bulk-approve")
    ResponseEntity<Void> bulkApprove(@RequestBody List<UUID> ids) {
        events.bulk(ids, true);
        return ResponseEntity.ok().build();
    }

    @PostMapping("/api/v1/admin/events/bulk-suspend")
    ResponseEntity<Void> bulkSuspend(@RequestBody List<UUID> ids) {
        events.bulk(ids, false);
        return ResponseEntity.ok().build();
    }
}
