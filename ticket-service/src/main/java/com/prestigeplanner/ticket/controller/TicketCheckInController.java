package com.prestigeplanner.ticket.controller;

import com.prestigeplanner.ticket.config.Identity;
import com.prestigeplanner.ticket.dto.request.CheckInRequest;
import com.prestigeplanner.ticket.dto.response.CheckInResultResponse;
import com.prestigeplanner.ticket.service.TicketCheckInService;

import lombok.RequiredArgsConstructor;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@ConditionalOnProperty(name = "prestigeplanner.ticket.persistence-enabled", havingValue = "true")
@RequiredArgsConstructor
public class TicketCheckInController {
    private final TicketCheckInService service;

    @GetMapping("/api/v1/tickets/check-in-policy")
    public java.util.Map<String, Long> checkInPolicy() { return service.checkInPolicy(); }

    @PostMapping("/api/v1/tickets/check-in")
    public CheckInResultResponse checkIn(
            @RequestBody CheckInRequest request, Authentication authentication) {
        return service.checkIn(request, Identity.user(authentication));
    }
}
