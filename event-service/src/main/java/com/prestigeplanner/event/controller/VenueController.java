package com.prestigeplanner.event.controller;

import com.prestigeplanner.event.config.Identity;
import com.prestigeplanner.event.dto.request.VenueRequest;
import com.prestigeplanner.event.dto.response.VenueResponse;
import com.prestigeplanner.event.service.VenueService;

import jakarta.validation.Valid;

import lombok.RequiredArgsConstructor;

import org.springframework.http.*;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.*;

@RestController
@RequiredArgsConstructor
public class VenueController {
    private final VenueService venues;

    @GetMapping("/api/v1/organizer/venues")
    List<VenueResponse> list(Authentication a) {
        return venues.findAll(Identity.user(a));
    }

    @PostMapping("/api/v1/organizer/venues")
    ResponseEntity<VenueResponse> create(Authentication a, @Valid @RequestBody VenueRequest r) {
        return ResponseEntity.status(HttpStatus.CREATED).body(venues.create(Identity.user(a), r));
    }

    @PutMapping("/api/v1/organizer/venues/{id}")
    VenueResponse update(Authentication a, @PathVariable UUID id, @RequestBody VenueRequest r) {
        return venues.update(id, Identity.user(a), r);
    }

    @DeleteMapping("/api/v1/organizer/venues/{id}")
    ResponseEntity<Void> delete(Authentication a, @PathVariable UUID id) {
        venues.delete(id, Identity.user(a));
        return ResponseEntity.noContent().build();
    }
}
