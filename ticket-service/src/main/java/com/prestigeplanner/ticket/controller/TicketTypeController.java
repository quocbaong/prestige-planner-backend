package com.prestigeplanner.ticket.controller;

import com.prestigeplanner.ticket.config.Identity;
import com.prestigeplanner.ticket.dto.request.CreateTicketTypeRequest;
import com.prestigeplanner.ticket.dto.request.UpdateTicketTypeRequest;
import com.prestigeplanner.ticket.dto.response.TicketTypeResponse;
import com.prestigeplanner.ticket.service.TicketTypeService;

import lombok.RequiredArgsConstructor;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@ConditionalOnProperty(name = "prestigeplanner.ticket.persistence-enabled", havingValue = "true")
@RequiredArgsConstructor
public class TicketTypeController {
    private final TicketTypeService service;

    @GetMapping("/api/v1/organizer/events/{eventId}/ticket-types")
    public List<TicketTypeResponse> list(
            @PathVariable UUID eventId, Authentication authentication) {
        return service.list(eventId, Identity.user(authentication));
    }

    @PostMapping("/api/v1/organizer/events/{eventId}/ticket-types")
    @ResponseStatus(HttpStatus.CREATED)
    public TicketTypeResponse create(
            @PathVariable UUID eventId,
            Authentication authentication,
            @RequestBody CreateTicketTypeRequest request) {
        return service.create(eventId, Identity.user(authentication), request);
    }

    @PutMapping("/api/v1/organizer/events/{eventId}/ticket-types/{id}")
    public TicketTypeResponse update(
            @PathVariable UUID eventId,
            @PathVariable UUID id,
            Authentication authentication,
            @RequestBody UpdateTicketTypeRequest request) {
        return service.update(eventId, Identity.user(authentication), id, request);
    }

    @DeleteMapping("/api/v1/organizer/events/{eventId}/ticket-types/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(
            @PathVariable UUID eventId, @PathVariable UUID id, Authentication authentication) {
        service.delete(eventId, Identity.user(authentication), id);
    }
}
