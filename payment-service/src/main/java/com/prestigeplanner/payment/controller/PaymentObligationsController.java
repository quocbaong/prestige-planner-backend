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
    public ObligationsResponse obligations(@RequestParam UUID organizerId) {
        return service.obligations(organizerId);
    }
}
