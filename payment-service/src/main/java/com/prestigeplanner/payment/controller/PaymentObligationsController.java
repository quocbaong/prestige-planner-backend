package com.prestigeplanner.payment.controller;

import com.prestigeplanner.payment.dto.response.ObligationsResponse;
import com.prestigeplanner.payment.service.PaymentObligationsService;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/internal/finance")
@ConditionalOnProperty(name = "prestigeplanner.payment.persistence-enabled", havingValue = "true")
public class PaymentObligationsController {
    private final PaymentObligationsService service;

    public PaymentObligationsController(PaymentObligationsService service) {
        this.service = service;
    }

    @GetMapping("/obligations")
    public ObligationsResponse obligations(@RequestParam(required = false) UUID organizerId,
                                           @RequestParam(required = false) UUID userId,
                                           @RequestParam(required = false) String role) {
        if (organizerId != null && userId == null && role == null) return service.obligations(organizerId);
        if (userId == null || role == null || organizerId != null)
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.BAD_REQUEST, "C\u1ea7n userId v\u00e0 role ho\u1eb7c organizerId");
        return service.obligations(userId, role);
    }
}
