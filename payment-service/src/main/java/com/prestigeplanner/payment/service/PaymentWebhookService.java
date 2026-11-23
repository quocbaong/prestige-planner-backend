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
        if (WebhookVerification.PING.equals(verdict.status())) {
            log.info("Acknowledged {} webhook URL probe without posting", provider.providerName());
            return;
        }
        if (WebhookVerification.STALE.equals(verdict.status())) {
            // A late delivery is still evidence. Record it before acknowledging, so a real payment that
            // arrived after a long retry or a gateway sample is visible to reconciliation instead of
            // existing only in a log line. The age check itself is only a guard for PayOS's 2023 sample.
            String eventId = isBlank(verdict.providerEventId())
                    ? "stale:" + (isBlank(verdict.orderCode()) ? "unknown" : verdict.orderCode())
                    : verdict.providerEventId();
            int recorded = webhooks.insertIfNew(UUID.randomUUID(), provider.providerName(), eventId,
                    verdict.orderCode(), verdict.amount(), WebhookVerification.STALE, "STALE");
            log.warn("Acknowledged stale {} webhook {} for order {} without posting; recorded={}",
                    provider.providerName(), eventId, verdict.orderCode(), recorded == 1);
            return;
        }
        if (isBlank(verdict.providerEventId()))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Webhook carried no event id");

        settle(provider.providerName(), verdict.providerEventId(), verdict.orderCode(), verdict.amount(),
                verdict.status());
    }

    /**
     * The one place money is posted, whether the news came from a webhook or from a gateway snapshot.
     *
     * <p>Both callers pass the gateway's own event id for the settlement, which is what lets the two paths
     * recognise each other: the reconciliation job settles with the transfer reference, and the late webhook
     * carrying that same reference collapses into the receipt row already written.
     *
     * <p>Answering twice is normal here, and never moves the ledger twice: the receipt row is unique on
     * {@code (provider, providerEventId)} and the capture is a conditional update.
     */
    @Transactional
    public void settle(String providerName, String providerEventId, String orderCode, BigDecimal amount,
                       String status) {
        UUID rowId = UUID.randomUUID();
        if (webhooks.insertIfNew(rowId, providerName, providerEventId, orderCode, amount, status, null) == 0) {
            // This delivery was already recorded, which means a previous one committed everything below.
            // The gateway is retrying because it never saw our 2xx; answering 2xx again is the whole point.
            log.info("Ignoring replayed {} webhook {}", providerName, providerEventId);
            return;
        }

        if (!WebhookVerification.PAID.equals(status)) {
            closeFailedPayment(rowId, providerName, providerEventId, orderCode, status);
            return;
        }
        if (isBlank(orderCode))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Webhook carried no payment reference");

        PaymentAuthorization authorization = authorizations
                .findByProviderOrderCode(providerName, orderCode)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "No payment authorisation for reference " + orderCode));

        if (amount == null || amount.compareTo(authorization.getAmount()) != 0) {
            // The gateway vouched for this body, so the amount really is what it says. What it does not
            // match is what this platform asked for, and moving that number into the ledger would record
            // money nobody here authorised. Keep the receipt, answer 2xx (a retry cannot fix it) and make
            // the mismatch loud enough to be reconciled by hand.
            //
            // Marking the row is what ends the infinite retry: the reconciliation job scans PENDING rows,
            // and a mismatch recorded only on the receipt left the row PENDING, so every pass asked again,
            // got ALREADY_SETTLED from the duplicate receipt, and wrote nothing. The conditional update
            // keeps a settled booking from being downgraded by a late, bogus delivery.
            authorizations.markStatusIfPending(authorization.getRegistrationId(), "AMOUNT_MISMATCH");
            webhooks.recordOutcome(rowId, "AMOUNT_MISMATCH");
            log.warn("Refusing to post: {} webhook for registration {} quoted {}, authorised {}",
                    providerName, authorization.getRegistrationId(), amount,
                    authorization.getAmount());
            return;
        }

        UUID registrationId = authorization.getRegistrationId();
        if (!finance.hasTransaction(registrationId)) {
            // The authorisation exists but there is no transaction row to post the money against: older
            // rows were written without a user, and transactions.user_id is NOT NULL. No retry can fix
            // this, so answer 2xx to stop the gateway and leave the row where a person will find it. The
            // conditional update never downgrades a row that has already settled.
            authorizations.markStatusIfPending(registrationId, "NEEDS_REVIEW");
            webhooks.recordOutcome(rowId, "NEEDS_REVIEW");
            log.error("UNPOSTED MONEY: {} payment {} for registration {} has no transaction row; "
                    + "flagged NEEDS_REVIEW", providerName, providerEventId, registrationId);
            return;
        }
        // The same rule the client-triggered capture used to run, so there is one definition of what a
        // paid registration looks like in the ledger; the difference is only who is allowed to trigger it.
        if (!finance.capture(registrationId)) {
            // Someone already settled this registration: reconciliation found the payment first and the
            // webhook arrived late under a different gateway id, or vice versa. The ledger must not move
            // twice, and order-service must not be told to issue the same tickets twice.
            webhooks.recordOutcome(rowId, "ALREADY_SETTLED");
            log.info("Payment for registration {} was already settled; recording {} as a late duplicate",
                    registrationId, providerEventId);
            return;
        }
        authorizations.markStatus(registrationId, SUCCEEDED);
        appendSucceeded(authorization, providerName, providerEventId, orderCode, amount);
        webhooks.recordOutcome(rowId, "ACCEPTED");
    }

    /**
     * A signed non-PAID delivery ends the payment attempt. It must not leave the authorisation PENDING:
     * order-service would keep the seats until its cleanup timer, and the attendee would have no signal
     * that the attempt failed. A row that already settled is never downgraded.
     */
    private void closeFailedPayment(UUID rowId, String providerName, String providerEventId,
                                    String orderCode, String status) {
        if (isBlank(orderCode)) {
            webhooks.recordOutcome(rowId, "IGNORED_" + status);
            return;
        }
        var authorization = authorizations.findByProviderOrderCode(providerName, orderCode).orElse(null);
        if (authorization == null) {
            webhooks.recordOutcome(rowId, "IGNORED_" + status);
            log.warn("Failed {} webhook {} names unknown order {}; receipt kept for reconciliation",
                    providerName, providerEventId, orderCode);
            return;
        }
        if (authorizations.markStatusIfPending(authorization.getRegistrationId(), "FAILED") == 0) {
            // A late/settled row is not a failed payment. Keep the receipt and ignore the downgrade.
            webhooks.recordOutcome(rowId, "IGNORED_" + status);
            log.info("Ignoring {} webhook {} for registration {} because the authorization is already terminal",
                    providerName, providerEventId, authorization.getRegistrationId());
            return;
        }
        appendFailed(authorization, providerName, providerEventId, orderCode, status);
        webhooks.recordOutcome(rowId, "FAILED");
        log.warn("{} payment {} failed for registration {}; authorization closed",
                providerName, orderCode, authorization.getRegistrationId());
    }

    private void appendFailed(PaymentAuthorization authorization, String provider, String providerEventId, String orderCode,
                              String status) {
        UUID registrationId = authorization.getRegistrationId();
        if ("SERVICE_BOOKING".equals(authorization.getPurpose())) {
            appendBooking(authorization, "marketplace.payment.failed", new BookingPaymentFailed(registrationId,
                    authorization.getBookingId(), authorization.getPaymentKind(), status, Instant.now().toString()));
            return;
        }
        UUID eventId = UUID.nameUUIDFromBytes(
                ("payment-failed:" + provider + ":" + providerEventId).getBytes(StandardCharsets.UTF_8));
        String occurredAt = Instant.now().toString();
        var envelope = new KafkaEventEnvelope<>(
                eventId,
                "payment.failed",
                "v1",
                occurredAt,
                "payment-service",
                registrationId.toString(),
                registrationId,
                new PaymentFailedEvent(registrationId, orderCode, provider, status, occurredAt));
        outbox.append(eventId, "payment.failed", registrationId, toJson(envelope));
    }

    /**
     * Settles money the gateway itself reports as paid, on behalf of the reconciliation job.
     *
     * <p>It differs from {@link #settle} in one place: a receipt row written by an earlier delivery does
     * not end the attempt. That row may say {@code AMOUNT_MISMATCH} or {@code IGNORED_FAILED}, and the
     * gateway may since have reported the same payment as fully paid; the receipt records an earlier
     * conclusion, not the ledger. What makes this safe to repeat is capture itself, which moves the
     * registration out of PENDING with a conditional update, so only one caller can post the money.
     *
     * <p>This is also why a mismatch here writes the row status: returning {@code AMOUNT_MISMATCH} without
     * it left the authorisation PENDING, and every pass asked the same unanswerable question again.
     */
    @Transactional
    public Outcome settleFromGateway(String providerName, String providerEventId, String orderCode,
                                     BigDecimal amount) {
        if (isBlank(orderCode))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Gateway reported no payment reference");
        PaymentAuthorization authorization = authorizations
                .findByProviderOrderCode(providerName, orderCode)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "No payment authorisation for reference " + orderCode));

        UUID rowId = UUID.randomUUID();
        boolean firstReceipt = webhooks.insertIfNew(rowId, providerName, providerEventId, orderCode, amount,
                WebhookVerification.PAID, null) == 1;
        if (amount == null || amount.compareTo(authorization.getAmount()) != 0) {
            authorizations.markStatusIfPending(authorization.getRegistrationId(), "AMOUNT_MISMATCH");
            recordOutcome(rowId, firstReceipt, providerName, providerEventId, "AMOUNT_MISMATCH");
            log.warn("Refusing to post: {} reports {} paid for registration {}, authorised {}",
                    providerName, amount, authorization.getRegistrationId(), authorization.getAmount());
            return Outcome.AMOUNT_MISMATCH;
        }

        UUID registrationId = authorization.getRegistrationId();
        if (!finance.hasTransaction(registrationId)) {
            // The gateway says the money arrived, but there is no transaction row to post it against.
            // Marking the row terminal is what stops the next pass from asking the same unanswerable
            // question; the receipt says why, and a person has to repair the ledger side.
            authorizations.markStatusIfPending(registrationId, "NEEDS_REVIEW");
            recordOutcome(rowId, firstReceipt, providerName, providerEventId, "NEEDS_REVIEW");
            log.error("UNPOSTED MONEY: {} payment {} for registration {} has no transaction row; "
                    + "flagged NEEDS_REVIEW", providerName, providerEventId, registrationId);
            return Outcome.NEEDS_REVIEW;
        }
        if (!finance.capture(registrationId)) {
            // Capture is the idempotency barrier: false means the ledger already holds this money. If the
            // row is still PENDING, an earlier delivery recorded a non-settling outcome; repair it so the
            // job stops scanning a payment that has already arrived.
            authorizations.markStatus(registrationId, SUCCEEDED);
            if (firstReceipt) webhooks.recordOutcome(rowId, "ALREADY_SETTLED");
            log.info("Payment for registration {} was already settled; {} adds nothing", registrationId,
                    providerEventId);
            return Outcome.ALREADY_SETTLED;
        }
        authorizations.markStatus(registrationId, SUCCEEDED);
        appendSucceeded(authorization, providerName, providerEventId, orderCode, amount);
        recordOutcome(rowId, firstReceipt, providerName, providerEventId, "ACCEPTED");
        return Outcome.ACCEPTED;
    }

    private void recordOutcome(UUID rowId, boolean firstReceipt, String providerName, String providerEventId,
                               String outcome) {
        if (firstReceipt) {
            webhooks.recordOutcome(rowId, outcome);
        } else {
            webhooks.recordOutcome(providerName, providerEventId, outcome);
        }
    }

    /** What a settlement attempt concluded; the reconciliation job counts each answer. */
    public enum Outcome {
        /** Capture ran and the ledger moved. */
        ACCEPTED,
        /** The ledger already held this payment; nothing moved and the row was repaired to SUCCEEDED. */
        ALREADY_SETTLED,
        /** The gateway paid a different amount than this platform authorised; nothing was posted. */
        AMOUNT_MISMATCH,
        /** The authorisation has no transaction row to post against; the row is flagged for a person. */
        NEEDS_REVIEW
    }

    /**
     * Tells order-service that money exists for a registration that is no longer payable, but could not
     * be posted as a normal ticket sale. This is the terminal-row counterpart of {@code payment.succeeded}:
     * the ledger cannot move (wrong amount, or no transaction row), but the refund obligation is real and
     * must not stay only in a log line.
     *
     * <p>The event id is derived from the gateway reference, so a retry of the same reconciliation pass
     * cannot create a second refund work item.
     */
    public void publishRefundRequired(UUID registrationId, String provider, String providerEventId,
                                      String orderCode, BigDecimal amount, String reason) {
        UUID eventId = UUID.nameUUIDFromBytes(
                ("payment-refund-required:" + provider + ":" + providerEventId)
                        .getBytes(StandardCharsets.UTF_8));
        String occurredAt = Instant.now().toString();
        var envelope = new KafkaEventEnvelope<>(
                eventId,
                "payment.refund-required",
                "v1",
                occurredAt,
                "payment-service",
                registrationId.toString(),
                registrationId,
                new PaymentRefundRequiredEvent(registrationId, orderCode, amount, provider,
                        reason, occurredAt));
        outbox.append(eventId, "payment.refund-required", registrationId, toJson(envelope));
    }

    private void appendSucceeded(PaymentAuthorization authorization, String provider, String providerEventId, String orderCode,
                                 BigDecimal amount) {
        UUID registrationId = authorization.getRegistrationId();
        if ("SERVICE_BOOKING".equals(authorization.getPurpose())) {
            appendBooking(authorization, "marketplace.payment.succeeded", new BookingPaymentSucceeded(registrationId,
                    authorization.getBookingId(), authorization.getPaymentKind(), amount, provider, Instant.now().toString()));
            return;
        }
        // Derived from the gateway's event id so that a re-delivery would append the same event rather than
        // a second one, even if it somehow got past the receipt row.
        UUID eventId = UUID.nameUUIDFromBytes(
                ("payment-succeeded:" + provider + ":" + providerEventId).getBytes(StandardCharsets.UTF_8));
        String occurredAt = Instant.now().toString();
        var envelope = new KafkaEventEnvelope<>(
                eventId,
                "payment.succeeded",
                "v1",
                occurredAt,
                "payment-service",
                registrationId.toString(),
                registrationId,
                new PaymentSucceededEvent(registrationId, orderCode, amount, provider, occurredAt));
        outbox.append(eventId, "payment.succeeded", registrationId, toJson(envelope));
    }

    private void appendBooking(PaymentAuthorization authorization, String type, Object payload) {
        UUID paymentId = authorization.getRegistrationId();
        UUID eventId = UUID.nameUUIDFromBytes((type + ":" + paymentId).getBytes(StandardCharsets.UTF_8));
        var envelope = new KafkaEventEnvelope<>(eventId, type, "v1", Instant.now().toString(),
                "payment-service", paymentId.toString(), paymentId, payload);
        outbox.append(eventId, type, paymentId, toJson(envelope));
    }

    public record BookingPaymentSucceeded(UUID paymentId, String bookingId, String kind, BigDecimal amount,
                                          String provider, String paidAt) { }
    public record BookingPaymentFailed(UUID paymentId, String bookingId, String kind, String gatewayStatus,
                                       String failedAt) { }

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

    /** Money exists for a cancelled registration; order-service turns this into a refund work item. */
    public record PaymentRefundRequiredEvent(UUID registrationId, String providerOrderCode, BigDecimal amount,
                                             String provider, String reason, String detectedAt) { }

    /** A signed failed attempt; order-service releases the hold and closes the pending registration. */
    public record PaymentFailedEvent(UUID registrationId, String providerOrderCode, String provider,
                                     String gatewayStatus, String failedAt) { }
}
