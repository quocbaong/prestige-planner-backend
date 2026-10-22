package com.prestigeplanner.payment.controller;

import com.prestigeplanner.payment.service.PaymentWebhookService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * The gateway's callback. Deliberately outside {@code /api/v1/internal/**}: that prefix is permitAll for a
 * different reason -- service-to-service calls -- and putting a webhook there would hide which of the two
 * is actually guarding it. The signature is the guard here, not Spring Security.
 */
@RestController
@RequestMapping("/api/v1/payments/webhooks")
@ConditionalOnProperty(name = "prestigeplanner.payment.persistence-enabled", havingValue = "true")
public class PaymentWebhookController {
    private final PaymentWebhookService service;

    public PaymentWebhookController(PaymentWebhookService service) {
        this.service = service;
    }

    /**
     * The body is bound to a String rather than to a DTO: the gateway signs the payload it sent, and only
     * that exact document can be verified. Deserialising into a DTO and re-serialising it would verify a
     * copy, not the arrival.
     */
    @PostMapping("/{provider}")
    public ResponseEntity<Void> receive(@PathVariable String provider,
                                        @RequestHeader Map<String, String> headers,
                                        @RequestBody(required = false) String rawBody) {
        service.handle(provider, rawBody == null ? "" : rawBody, headers);
        return ResponseEntity.ok().build();
    }
}
