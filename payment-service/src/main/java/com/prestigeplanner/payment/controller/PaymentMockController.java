package com.prestigeplanner.payment.controller;

import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import java.util.UUID;

@RestController
public class PaymentMockController {
    @GetMapping(value = "/api/v1/test/payment-mock-ui", produces = MediaType.TEXT_HTML_VALUE)
    public String mockUi(@RequestParam UUID regId) {
        return "<!doctype html><html><body><h1>Mock payment</h1><p>Registration: " + regId +
                "</p><p>Status: PENDING</p></body></html>";
    }
}
