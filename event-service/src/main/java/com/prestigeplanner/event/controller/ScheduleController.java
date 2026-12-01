package com.prestigeplanner.event.controller;

import com.prestigeplanner.event.config.Identity;
import com.prestigeplanner.event.dto.request.ScheduleRequest;
import com.prestigeplanner.event.dto.response.ScheduleResponse;
import com.prestigeplanner.event.service.ScheduleService;
import com.prestigeplanner.event.support.IdempotencyGuard;

import jakarta.validation.Valid;

import lombok.RequiredArgsConstructor;

import org.springframework.http.*;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.*;

@RestController
@RequiredArgsConstructor
public class ScheduleController {
    private final ScheduleService schedules;

    @GetMapping("/api/v1/organizer/events/{eventId}/schedules")
    List<ScheduleResponse> list(Authentication a, @PathVariable UUID eventId) {
        return schedules.findOwned(eventId, Identity.user(a));
    }

    @PostMapping("/api/v1/organizer/events/{eventId}/schedules")
    ResponseEntity<ScheduleResponse> create(
            Authentication a,
            @PathVariable UUID eventId,
            @Valid @RequestBody ScheduleRequest r,
            @RequestHeader(name = IdempotencyGuard.HEADER, required = false) String key) {
        UUID owner = Identity.user(a);
        if (key == null) {
            return ResponseEntity.status(HttpStatus.CREATED).body(schedules.create(eventId, owner, r));
        }
        var result = schedules.create(eventId, owner, r, key);
        return ResponseEntity.status(result.replayed() ? HttpStatus.OK : HttpStatus.CREATED)
                .body(result.resource());
    }

    @PutMapping("/api/v1/organizer/events/{eventId}/schedules/{id}")
    ScheduleResponse update(
            Authentication a,
            @PathVariable UUID eventId,
            @PathVariable UUID id,
            @RequestBody ScheduleRequest r) {
        return schedules.update(eventId, id, Identity.user(a), r);
    }

    @DeleteMapping("/api/v1/organizer/events/{eventId}/schedules/{id}")
    ResponseEntity<Void> delete(
            Authentication a, @PathVariable UUID eventId, @PathVariable UUID id) {
        schedules.delete(eventId, id, Identity.user(a));
        return ResponseEntity.noContent().build();
    }
}
