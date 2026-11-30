package com.prestigeplanner.event.controller;

import com.prestigeplanner.event.config.Identity;
import com.prestigeplanner.event.dto.request.TimelineRequest;
import com.prestigeplanner.event.dto.response.TimelineResponse;
import com.prestigeplanner.event.service.TimelineService;
import com.prestigeplanner.event.support.IdempotencyGuard;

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
            Authentication a,
            @PathVariable UUID eventId,
            @Valid @RequestBody TimelineRequest r,
            @RequestHeader(name = IdempotencyGuard.HEADER, required = false) String key) {
        UUID owner = Identity.user(a);
        if (key == null) {
            return ResponseEntity.status(HttpStatus.CREATED).body(timelines.create(eventId, owner, r));
        }
        var result = timelines.create(eventId, owner, r, key);
        return ResponseEntity.status(result.replayed() ? HttpStatus.OK : HttpStatus.CREATED)
                .body(result.resource());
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
