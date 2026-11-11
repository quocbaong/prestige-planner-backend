package com.prestigeplanner.order.controller;

import com.prestigeplanner.order.config.Identity;
import com.prestigeplanner.order.dto.request.RegisterEventRequest;
import com.prestigeplanner.order.dto.response.PaymentAuthorizationResponse;
import com.prestigeplanner.order.dto.response.RegistrationDetailResponse;
import com.prestigeplanner.order.service.RegistrationService;

import lombok.RequiredArgsConstructor;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@ConditionalOnProperty(name = "prestigeplanner.order.persistence-enabled", havingValue = "true")
@RequiredArgsConstructor
public class RegistrationController {
    private final RegistrationService service;

    @PostMapping("/api/v1/events/{eventId}/registrations/register")
    @ResponseStatus(HttpStatus.CREATED)
    public RegistrationDetailResponse register(
            @PathVariable UUID eventId,
            Authentication authentication,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestBody RegisterEventRequest request) {
        if (idempotencyKey == null || idempotencyKey.isBlank())
            return service.register(
                    eventId,
                    Identity.user(authentication),
                    Identity.name(authentication),
                    Identity.email(authentication),
                    request);
        return service.register(
                eventId,
                Identity.user(authentication),
                Identity.name(authentication),
                Identity.email(authentication),
                idempotencyKey,
                request);
    }

    @PostMapping("/api/v1/events/{eventId}/registrations/{registrationId}/confirm")
    public RegistrationDetailResponse confirm(
            @PathVariable UUID eventId,
            @PathVariable UUID registrationId,
            Authentication authentication) {
        return service.confirm(eventId, registrationId, Identity.user(authentication));
    }

    @PostMapping("/api/v1/events/{eventId}/registrations/{registrationId}/cancel")
    public RegistrationDetailResponse cancel(
            @PathVariable UUID eventId,
            @PathVariable UUID registrationId,
            Authentication authentication) {
        return service.cancel(eventId, registrationId, Identity.user(authentication));
    }

    @GetMapping("/api/v1/attendee/registrations")
    public List<RegistrationDetailResponse> mine(Authentication authentication) {
        return service.mine(Identity.user(authentication));
    }

    @GetMapping("/api/v1/attendee/registrations/{registrationId}")
    public RegistrationDetailResponse detail(
            @PathVariable UUID registrationId, Authentication authentication) {
        return service.mineDetail(registrationId, Identity.user(authentication));
    }

    /**
     * Returns the link the attendee can pay with, replacing it when the gateway has closed the old one, and
     * reporting a payment that already arrived instead of minting a second link. A POST because the retry
     * may create a new link at the gateway.
     */
    @PostMapping("/api/v1/attendee/registrations/{registrationId}/payment-link")
    public PaymentAuthorizationResponse paymentLink(
            @PathVariable UUID registrationId, Authentication authentication) {
        return service.paymentLink(registrationId, Identity.user(authentication));
    }
}
