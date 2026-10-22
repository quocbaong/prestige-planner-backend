package com.prestigeplanner.payment.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.payment.entity.PaymentAuthorization;
import com.prestigeplanner.payment.kafka.event.KafkaEventEnvelope;
import com.prestigeplanner.payment.provider.PaymentProvider;
import com.prestigeplanner.payment.provider.PaymentProviderService;
import com.prestigeplanner.payment.provider.WebhookVerification;
import com.prestigeplanner.payment.repository.PaymentAuthorizationRepository;
import com.prestigeplanner.payment.repository.PaymentOutboxRepository;
import com.prestigeplanner.payment.repository.PaymentWebhookRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * Turns a gateway callback into the only thing that may move money: a verified webhook.
 *
 * <p>Everything happens in one transaction on purpose. The receipt row, the ledger entry and the outbox
 * event are either all true or all absent, so there is no window in which money is recorded as arrived
 * but the tickets are never announced -- and no window in which a half-applied webhook blocks its own
 * retry.
 */
@Service
@ConditionalOnProperty(name = "prestigeplanner.payment.persistence-enabled", havingValue = "true")
public class PaymentWebhookService {
    private static final Logger log = LoggerFactory.getLogger(PaymentWebhookService.class);
    private static final String SUCCEEDED = "SUCCEEDED";

    private final PaymentProviderService providers;
    private final PaymentWebhookRepository webhooks;
    private final PaymentAuthorizationRepository authorizations;
    private final PaymentFinanceService finance;
    private final PaymentOutboxRepository outbox;
    private final ObjectMapper json;

    public PaymentWebhookService(PaymentProviderService providers, PaymentWebhookRepository webhooks,
                                 PaymentAuthorizationRepository authorizations, PaymentFinanceService finance,
                                 PaymentOutboxRepository outbox, ObjectMapper json) {
        this.providers = providers;
        this.webhooks = webhooks;
        this.authorizations = authorizations;
        this.finance = finance;
        this.outbox = outbox;
        this.json = json;
    }

    @Transactional
    public void handle(String providerName, String rawBody, Map<String, String> headers) {
        // Unknown name is an IllegalArgumentException, which the service's error handling already maps to
        // 400 -- and nothing is written before the provider has spoken.
        PaymentProvider provider = providers.require(providerName);
        WebhookVerification verdict = provider.verifyWebhook(rawBody, headers);
        if (!verdict.valid()) {
            // The reason is for the log only; a gateway must not be told which check it failed.
            log.warn("Refused {} webhook: {}", provider.providerName(), verdict.failureReason());
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Webhook verification failed");
        }
        if (WebhookVerification.PING.equals(verdict.status())
                || WebhookVerification.STALE.equals(verdict.status())) {
            log.info("Acknowledged {} webhook without posting ({})", provider.providerName(), verdict.status());
            return;
        }
        if (isBlank(verdict.providerEventId()))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Webhook carried no event id");

        UUID rowId = UUID.randomUUID();
        if (webhooks.insertIfNew(rowId, provider.providerName(), verdict.providerEventId(), verdict.orderCode(),
                verdict.amount(), verdict.status(), null) == 0) {
            // This delivery was already recorded, which means a previous one committed everything below.
            // The gateway is retrying because it never saw our 2xx; answering 2xx again is the whole point.
            log.info("Ignoring replayed {} webhook {}", provider.providerName(), verdict.providerEventId());
            return;
        }

        if (!WebhookVerification.PAID.equals(verdict.status())) {
            webhooks.recordOutcome(rowId, "IGNORED_" + verdict.status());
            return;
        }
        if (isBlank(verdict.orderCode()))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Webhook carried no payment reference");

        PaymentAuthorization authorization = authorizations
                .findByProviderOrderCode(provider.providerName(), verdict.orderCode())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "No payment authorisation for reference " + verdict.orderCode()));

        if (verdict.amount() == null || verdict.amount().compareTo(authorization.getAmount()) != 0) {
            // The gateway vouched for this body, so the amount really is what it says. What it does not
            // match is what this platform asked for, and moving that number into the ledger would record
            // money nobody here authorised. Keep the receipt, answer 2xx (a retry cannot fix it) and make
            // the mismatch loud enough to be reconciled by hand.
            webhooks.recordOutcome(rowId, "AMOUNT_MISMATCH");
            log.warn("Refusing to post: {} webhook for registration {} quoted {}, authorised {}",
                    provider.providerName(), authorization.getRegistrationId(), verdict.amount(),
                    authorization.getAmount());
            return;
        }

        UUID registrationId = authorization.getRegistrationId();
        // The same rule the client-triggered capture used to run, so there is one definition of what a
        // paid registration looks like in the ledger; the difference is only who is allowed to trigger it.
        finance.capture(registrationId);
        authorizations.markStatus(registrationId, SUCCEEDED);
        appendSucceeded(registrationId, provider.providerName(), verdict);
        webhooks.recordOutcome(rowId, "ACCEPTED");
    }

    private void appendSucceeded(UUID registrationId, String provider, WebhookVerification verdict) {
        // Derived from the gateway's event id so that a re-delivery would append the same event rather than
        // a second one, even if it somehow got past the receipt row.
        UUID eventId = UUID.nameUUIDFromBytes(
                ("payment-succeeded:" + provider + ":" + verdict.providerEventId()).getBytes(StandardCharsets.UTF_8));
        String occurredAt = Instant.now().toString();
        var envelope = new KafkaEventEnvelope<>(
                eventId,
                "payment.succeeded",
                "v1",
                occurredAt,
                "payment-service",
                registrationId.toString(),
                registrationId,
                new PaymentSucceededEvent(registrationId, verdict.orderCode(), verdict.amount(), provider, occurredAt));
        outbox.append(eventId, "payment.succeeded", registrationId, toJson(envelope));
    }

    private String toJson(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot serialize payment event", e);
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    /** What order-service needs to act: it keys ticket activation on the registration id. */
    public record PaymentSucceededEvent(UUID registrationId, String providerOrderCode, BigDecimal amount,
                                        String provider, String paidAt) { }
}
