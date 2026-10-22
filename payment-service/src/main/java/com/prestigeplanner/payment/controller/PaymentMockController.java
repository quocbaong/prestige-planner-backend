package com.prestigeplanner.payment.controller;

import com.prestigeplanner.payment.entity.PaymentAuthorization;
import com.prestigeplanner.payment.provider.WebhookVerification;
import com.prestigeplanner.payment.repository.PaymentAuthorizationRepository;
import com.prestigeplanner.payment.service.PaymentWebhookService;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;
import java.util.UUID;

/**
 * The sandbox stand-in for the gateway's hosted page. It settles a booking the way the real page does --
 * by producing a webhook -- and never by calling into order-service. If it did the latter, the sandbox
 * would be the one place where the pre-webhook trigger still worked, and the flow would differ from
 * production exactly where nobody looks.
 */
@RestController
@ConditionalOnProperty(name = "prestigeplanner.payment.persistence-enabled", havingValue = "true")
public class PaymentMockController {
    private final PaymentAuthorizationRepository authorizations;
    private final PaymentWebhookService webhooks;

    public PaymentMockController(PaymentAuthorizationRepository authorizations, PaymentWebhookService webhooks) {
        this.authorizations = authorizations;
        this.webhooks = webhooks;
    }

    @GetMapping(value = "/api/v1/test/payment-mock-ui", produces = MediaType.TEXT_HTML_VALUE)
    public String mockUi(@RequestParam UUID regId) {
        // A form with no action posts back to the URL it was served from, query string included, so the
        // payment still knows which registration it is paying for.
        return "<!doctype html><html><body><h1>Mock payment</h1><p>Registration: " + regId +
                "</p><form method=\"post\"><button type=\"submit\">Pay</button></form></body></html>";
    }

    @PostMapping(value = "/api/v1/test/payment-mock-ui", produces = MediaType.TEXT_HTML_VALUE)
    public String pay(@RequestParam UUID regId) {
        PaymentAuthorization authorization = authorizations.findByRegistrationId(regId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "No payment authorisation for registration " + regId));
        // Exactly the body the gateway would post: the order code it was handed and the amount it was
        // asked for. Every check behind it (receipt uniqueness, amount match, ledger posting, outbox
        // event) therefore runs for real; only the signature is missing, which MOCK declares by design.
        String body = "{\"orderCode\":\"" + authorization.getProviderOrderCode()
                + "\",\"amount\":" + authorization.getAmount().toPlainString()
                + ",\"status\":\"" + WebhookVerification.PAID + "\"}";
        webhooks.handle(authorization.getProvider(), body, Map.of());
        return "<!doctype html><html><body><h1>Mock payment</h1><p>Registration: " + regId +
                "</p><p>Status: PAID</p></body></html>";
    }
}
