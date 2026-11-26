package com.prestigeplanner.order.controller;

import com.prestigeplanner.order.config.Identity;
import com.prestigeplanner.order.dto.request.RegisterEventRequest;
import com.prestigeplanner.order.dto.response.OrderTicketItemResponse;
import com.prestigeplanner.order.dto.response.PaymentAuthorizationResponse;
import com.prestigeplanner.order.dto.response.RegistrationDetailResponse;
import com.prestigeplanner.order.service.RegistrationService;

import lombok.RequiredArgsConstructor;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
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

    /**
     * Events the caller may review: a CONFIRMED registration whose event has ended or that has a
     * checked-in ticket, once per event, newest first. Lives here because the registrations do; the
     * gateway routes this one path to order-service ahead of event-service's /attendee/reviews/**.
     */
    @GetMapping("/api/v1/attendee/reviews/reviewable")
    public List<ReviewableEvent> reviewable(Authentication authentication) {
        return reviewable(service.mine(Identity.user(authentication)), Instant.now());
    }

    public record ReviewableEvent(UUID eventId, String eventTitle, String eventBannerUrl,
                                  Instant eventDate, String eventVenue, UUID orderId, Instant attendedAt) {}

    public static List<ReviewableEvent> reviewable(List<RegistrationDetailResponse> mine, Instant now) {
        Map<UUID, ReviewableEvent> byEvent = new LinkedHashMap<>();
        for (RegistrationDetailResponse r : mine) {
            if (!"CONFIRMED".equals(r.getStatus()) || r.getEventId() == null) continue;
            Instant checkedIn = r.getTickets() == null ? null : r.getTickets().stream()
                    .map(OrderTicketItemResponse::getCheckedInAt).filter(Objects::nonNull)
                    .min(Comparator.naturalOrder()).orElse(null);
            boolean ended = r.getEventEndDate() != null && r.getEventEndDate().isBefore(now);
            if (checkedIn == null && !ended) continue;
            byEvent.putIfAbsent(r.getEventId(), new ReviewableEvent(r.getEventId(), r.getEventTitle(),
                    r.getEventBannerUrl(), r.getEventStartDate(), r.getEventVenue(), r.getId(),
                    checkedIn != null ? checkedIn : r.getEventEndDate()));
        }
        return byEvent.values().stream()
                .sorted(Comparator.comparing(ReviewableEvent::eventDate,
                        Comparator.nullsLast(Comparator.reverseOrder())))
                .toList();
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
