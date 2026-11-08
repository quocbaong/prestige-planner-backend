package com.prestigeplanner.order.controller;

import com.prestigeplanner.order.repository.RegistrationRepository;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/** ServiceTokenFilter authenticates requests to the internal API. */
@RestController
@ConditionalOnProperty(name = "prestigeplanner.order.persistence-enabled", havingValue = "true")
@RequestMapping("/api/v1/internal/orders")
public class InternalAttendeeStatusController {
    private final RegistrationRepository registrations;

    public InternalAttendeeStatusController(RegistrationRepository registrations) {
        this.registrations = registrations;
    }

    @GetMapping("/events/{eventId}/attendees/{userId}/status")
    public AttendeeStatus status(@PathVariable UUID eventId, @PathVariable UUID userId) {
        return registrations
                .findFirstByEventIdAndAttendeeIdAndStatusOrderByConfirmedAtDescIdAsc(eventId, userId, "CONFIRMED")
                .map(registration -> new AttendeeStatus(true, registration.getOrderNumber()))
                .orElseGet(() -> new AttendeeStatus(false, null));
    }

    public record AttendeeStatus(boolean hasConfirmedTicket, String registrationCode) {}
}
