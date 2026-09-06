package com.prestigeplanner.ticket.controller;

import com.prestigeplanner.ticket.dto.request.*;
import com.prestigeplanner.ticket.dto.response.*;
import com.prestigeplanner.ticket.service.ServiceCredentialValidator;
import com.prestigeplanner.ticket.service.TicketIssuanceService;
import com.prestigeplanner.ticket.service.TicketQueryService;

import lombok.RequiredArgsConstructor;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@ConditionalOnProperty(name = "prestigeplanner.ticket.persistence-enabled", havingValue = "true")
@RequiredArgsConstructor
public class TicketInternalController {
    private final TicketQueryService queries;
    private final TicketIssuanceService issuance;
    private final ServiceCredentialValidator credentials;
    private final com.prestigeplanner.ticket.service.TicketConfirmationService confirmation;
    private final com.prestigeplanner.ticket.repository.TicketRepository store;

    @PostMapping("/api/v1/internal/tickets/{registrationId}/prepare")
    public List<TicketItemResponse> prepare(
            @RequestHeader(value = "X-Service-Token", required = false) String token,
            @PathVariable UUID registrationId,
            @RequestParam(required = false) Integer maxAttendees) {
        credentials.validate(token);
        return confirmation.prepare(registrationId, maxAttendees);
    }

    @PostMapping("/api/v1/internal/tickets/{registrationId}/activate")
    public List<TicketItemResponse> activate(
            @RequestHeader(value = "X-Service-Token", required = false) String token,
            @PathVariable UUID registrationId) {
        credentials.validate(token);
        return store.activate(registrationId);
    }

    @PostMapping("/api/v1/internal/tickets/{registrationId}/release")
    public List<TicketItemResponse> release(
            @RequestHeader(value = "X-Service-Token", required = false) String token,
            @PathVariable UUID registrationId) {
        credentials.validate(token);
        return store.release(registrationId);
    }

    @PostMapping("/api/v1/internal/ticket-types/quote")
    public TicketQuoteResponse quote(
            @RequestHeader(value = "X-Service-Token", required = false) String token,
            @RequestBody TicketQuoteRequest request) {
        credentials.validate(token);
        return queries.quote(request);
    }

    @PostMapping("/api/v1/internal/tickets/issue")
    public List<TicketItemResponse> issue(
            @RequestHeader(value = "X-Service-Token", required = false) String token,
            @RequestBody IssueTicketRequest request) {
        credentials.validate(token);
        return issuance.issue(request);
    }

    @PostMapping("/api/v1/internal/tickets/repair-issue")
    public List<TicketItemResponse> repair(
            @RequestHeader(value = "X-Service-Token", required = false) String token,
            @RequestBody RepairIssueRequest request) {
        credentials.validate(token);
        return issuance.repair(request);
    }

    @PostMapping("/api/v1/internal/tickets/fulfillment-state")
    public FulfillmentStateResponse fulfillment(
            @RequestHeader(value = "X-Service-Token", required = false) String token,
            @RequestBody FulfillmentStateRequest request) {
        credentials.validate(token);
        return queries.fulfillment(request);
    }

    @PostMapping("/api/v1/internal/tickets/{registrationId}/confirm")
    public List<TicketItemResponse> confirm(
            @RequestHeader(value = "X-Service-Token", required = false) String token,
            @PathVariable UUID registrationId) {
        credentials.validate(token);
        return issuance.confirm(registrationId);
    }

    @GetMapping("/api/v1/internal/tickets")
    public List<TicketItemResponse> tickets(
            @RequestHeader(value = "X-Service-Token", required = false) String token,
            @RequestParam UUID registrationId) {
        credentials.validate(token);
        return queries.tickets(registrationId);
    }

    @PostMapping("/api/v1/internal/event-compatibility/events/{eventId}/ensure-default-ticket")
    public List<TicketTypeResponse> ensureDefault(
            @PathVariable UUID eventId,
            @RequestHeader(value = "X-Service-Token", required = false) String token) {
        credentials.validate(token);
        return queries.ensureDefault(eventId);
    }

    @GetMapping("/api/v1/internal/event-compatibility/events/{eventId}/ticket-types")
    public List<TicketTypeResponse> eventTicketTypes(
            @PathVariable UUID eventId,
            @RequestHeader(value = "X-Service-Token", required = false) String token) {
        credentials.validate(token);
        return queries.eventTicketTypes(eventId);
    }
}
