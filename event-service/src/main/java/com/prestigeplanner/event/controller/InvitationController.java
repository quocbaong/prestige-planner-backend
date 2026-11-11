package com.prestigeplanner.event.controller;

import com.prestigeplanner.event.config.Identity;
import com.prestigeplanner.event.dto.request.InvitationRequest;
import com.prestigeplanner.event.dto.response.InvitationResponse;
import com.prestigeplanner.event.service.InvitationService;

import jakarta.validation.Valid;

import lombok.RequiredArgsConstructor;

import org.springframework.http.*;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.*;

@RestController
@RequiredArgsConstructor
public class InvitationController {
    private final InvitationService invitations;

    @GetMapping("/api/v1/organizer/events/{eventId}/invitations")
    List<InvitationResponse> list(Authentication a, @PathVariable UUID eventId) {
        return invitations.findByEvent(eventId, Identity.user(a));
    }

    @PostMapping("/api/v1/organizer/events/{eventId}/invitations")
    ResponseEntity<List<InvitationResponse>> create(
            Authentication a, @PathVariable UUID eventId, @Valid @RequestBody InvitationRequest r) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(invitations.create(eventId, Identity.user(a), r));
    }

    @GetMapping("/api/v1/invitations/{token}")
    InvitationResponse get(@PathVariable String token) {
        return invitations.getByToken(token);
    }

    @GetMapping("/api/v1/invitations/{token}/accept")
    InvitationResponse accept(@PathVariable String token) {
        return invitations.accept(token);
    }
}
