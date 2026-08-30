package com.prestigeplanner.event.controller;

import com.prestigeplanner.event.config.Identity;
import com.prestigeplanner.event.dto.request.TimelineRequest;
import com.prestigeplanner.event.dto.response.TimelineResponse;
import com.prestigeplanner.event.service.TimelineService;

import jakarta.validation.Valid;

import lombok.RequiredArgsConstructor;

import org.springframework.http.*;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.*;

@RestController
@RequiredArgsConstructor
public class TimelineController {
    private final TimelineService timelines;

    @GetMapping("/api/v1/organizer/events/{eventId}/timelines")
    List<TimelineResponse> list(Authentication a, @PathVariable UUID eventId) {
        return timelines.findOwned(eventId, Identity.user(a));
    }

    @PostMapping("/api/v1/organizer/events/{eventId}/timelines")
    ResponseEntity<TimelineResponse> create(
            Authentication a, @PathVariable UUID eventId, @Valid @RequestBody TimelineRequest r) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(timelines.create(eventId, Identity.user(a), r));
    }

    @PutMapping("/api/v1/organizer/events/{eventId}/timelines/{id}")
    TimelineResponse update(
            Authentication a,
            @PathVariable UUID eventId,
            @PathVariable UUID id,
            @RequestBody TimelineRequest r) {
        return timelines.update(eventId, id, Identity.user(a), r);
    }

    @DeleteMapping("/api/v1/organizer/events/{eventId}/timelines/{id}")
    ResponseEntity<Void> delete(
            Authentication a, @PathVariable UUID eventId, @PathVariable UUID id) {
        timelines.delete(eventId, id, Identity.user(a));
        return ResponseEntity.noContent().build();
    }
}
