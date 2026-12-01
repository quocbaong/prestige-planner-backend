package com.prestigeplanner.event.controller;

import com.prestigeplanner.event.config.Identity;
import com.prestigeplanner.event.dto.request.*;
import com.prestigeplanner.event.dto.response.*;
import com.prestigeplanner.event.service.EventManagementService;
import com.prestigeplanner.event.support.IdempotencyGuard;

import jakarta.validation.Valid;

import lombok.RequiredArgsConstructor;

import org.springframework.http.*;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.*;

@RestController
@RequiredArgsConstructor
public class OrganizerEventController {
    private final EventManagementService events;

    @PostMapping("/api/v1/organizer/events")
    ResponseEntity<EventResponse> create(
            Authentication a,
            @Valid @RequestBody CreateEventRequest r,
            @RequestHeader(name = IdempotencyGuard.HEADER, required = false) String key) {
        UUID owner = Identity.user(a);
        if (key == null) {
            return ResponseEntity.status(HttpStatus.CREATED).body(events.create(owner, r));
        }
        var result = events.create(owner, r, key);
        return ResponseEntity.status(result.replayed() ? HttpStatus.OK : HttpStatus.CREATED)
                .body(result.resource());
    }

    @GetMapping("/api/v1/organizer/events")
    List<EventSummaryResponse> mine(Authentication a) {
        return events.findByOwner(Identity.user(a));
    }

    @GetMapping("/api/v1/organizer/events/{id}")
    EventResponse one(Authentication a, @PathVariable UUID id) {
        return events.findOwned(id, Identity.user(a));
    }

    // @Valid is inert today - UpdateEventRequest carries no constraints - and is the hook for any added
    // later. It must not gain one that refuses null, because an absent field here means "leave the
    // stored value alone"; the service states those rules instead.
    @PutMapping("/api/v1/organizer/events/{id}")
    EventResponse update(
            Authentication a, @PathVariable UUID id, @Valid @RequestBody UpdateEventRequest r) {
        return events.update(id, Identity.user(a), r);
    }

    @DeleteMapping("/api/v1/organizer/events/{id}")
    ResponseEntity<Void> delete(Authentication a, @PathVariable UUID id) {
        events.delete(id, Identity.user(a));
        return ResponseEntity.noContent().build();
    }

    @PatchMapping("/api/v1/organizer/events/{id}/publish")
    EventResponse publish(
            Authentication a,
            @PathVariable UUID id,
            @RequestBody(required = false) PublishEventRequest r) {
        return events.publish(id, Identity.user(a));
    }

    @PatchMapping("/api/v1/organizer/events/{id}/submit-approval")
    EventResponse submit(Authentication a, @PathVariable UUID id) {
        return events.submit(id, Identity.user(a));
    }

    @PatchMapping("/api/v1/organizer/events/{id}/toggle-sales")
    EventResponse toggle(Authentication a, @PathVariable UUID id) {
        return events.toggleSales(id, Identity.user(a));
    }

    @GetMapping("/api/v1/organizer/events/{id}/online-config")
    OnlineConfigResponse getOnlineConfig(Authentication a, @PathVariable UUID id) {
        return events.getOnlineConfig(id, Identity.user(a));
    }

    @PutMapping("/api/v1/organizer/events/{id}/online-config")
    OnlineConfigResponse updateOnlineConfig(
            Authentication a, @PathVariable UUID id, @RequestBody OnlineConfigRequest r) {
        return events.updateOnlineConfig(id, Identity.user(a), r);
    }
}
