package com.prestigeplanner.order.controller;

import com.prestigeplanner.order.config.Identity;
import com.prestigeplanner.order.dto.response.RegistrationDetailResponse;
import com.prestigeplanner.order.dto.response.RegistrationResponse;
import com.prestigeplanner.order.service.OrganizerRegistrationService;

import lombok.RequiredArgsConstructor;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@ConditionalOnProperty(name = "prestigeplanner.order.persistence-enabled", havingValue = "true")
@RequiredArgsConstructor
public class OrganizerRegistrationController {
    private final OrganizerRegistrationService service;

    @GetMapping("/api/v1/organizer/events/{eventId}/registrations")
    public List<RegistrationResponse> registrations(
            @PathVariable UUID eventId, Authentication authentication) {
        return service.registrations(eventId, Identity.user(authentication));
    }

    @GetMapping("/api/v1/organizer/events/{eventId}/registrations/{registrationId}")
    public RegistrationDetailResponse detail(
            @PathVariable UUID eventId,
            @PathVariable UUID registrationId,
            Authentication authentication) {
        return service.detail(eventId, registrationId, Identity.user(authentication));
    }
}
