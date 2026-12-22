package com.prestigeplanner.order.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.order.config.OrderRestClientFactory;
import com.prestigeplanner.order.dto.request.*;
import com.prestigeplanner.order.dto.response.*;
import com.prestigeplanner.order.exception.IdempotencyClaimLostException;
import com.prestigeplanner.order.exception.OrderApiException;
import com.prestigeplanner.order.kafka.event.RegistrationConfirmedEvent;
import com.prestigeplanner.order.repository.RegistrationRepository;
import com.prestigeplanner.order.validation.CanonicalTicketLines;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;

@Service
@ConditionalOnProperty(name = "prestigeplanner.order.persistence-enabled", havingValue = "true")
public class OrderApplicationService {
    private enum Target {
        CONFIRMED
    }

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Logger log = LoggerFactory.getLogger(OrderApplicationService.class);

    private final RegistrationRepository store;
    private final PaymentProvider payment;
    private final RestClient ticket;
    private final RestClient event;
    private final String token;
    private final String eventToken;
    private TransactionTemplate transactions;

    public OrderApplicationService(
            RegistrationRepository store, PaymentProvider payment, Environment env) {
        this.store = store;
        this.payment = payment;
        this.ticket = OrderRestClientFactory.create(env,
                env.getProperty("prestigeplanner.order.ticket-service-url", "http://localhost:8084"));
        this.event = OrderRestClientFactory.create(env,
                env.getProperty("prestigeplanner.order.event-service-url", "http://localhost:8083"));
        this.token =
                env.getProperty(
                        "prestigeplanner.order.ticket-compatibility-token",
                        "local-ticket-token");
        this.eventToken =
                env.getProperty(
                        "prestigeplanner.order.event-compatibility-token",
                        "local-event-token");
    }

    /** Spring wires it; unit tests that build the service by hand run the confirm step without one. */
    @Autowired(required = false)
    void transactions(PlatformTransactionManager manager) {
        this.transactions = new TransactionTemplate(manager);
    }

    // register() is deliberately not @Transactional. Each write is its own short transaction (the
    // repository is transactional), and no connection is held while event-, ticket- or payment-service
    // answer. Wrapping the whole booking held one connection per request and then asked for a second
    // one for the REQUIRES_NEW insert: with as many concurrent buyers as pooled connections, every
    // booking waited for a connection another booking held, until Hikari timed them all out.
    public RegistrationDetailResponse register(
            UUID eventId,
            UUID attendeeId,
            String name,
            String email,
            RegisterEventRequest request) {
        return register(eventId, attendeeId, name, email, null, request);
    }

    public RegistrationDetailResponse register(
            UUID eventId,
            UUID attendeeId,
            String name,
            String email,
            String idempotencyKey,
            RegisterEventRequest request) {
        if (request.getCouponCode() != null && !request.getCouponCode().isBlank())
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Coupon codes are not supported yet");
        String hash = requestHash(attendeeId, eventId, request);
        if (idempotencyKey != null && !idempotencyKey.isBlank()) {
            Optional<Map<String, Object>> idem = store.idempotency(attendeeId, idempotencyKey);
            if (idem.isPresent()) {
                Map<String, Object> claim = idem.orElseThrow();
                if (!hash.equals(String.valueOf(claim.get("request_hash"))))
                    throw coded("IDEMPOTENCY_PAYLOAD_MISMATCH");
                return resolveExisting(
                        eventId,
                        attendeeId,
                        name,
                        email,
                        request,
                        claim.get("registration_id"),
                        idempotencyKey);
            }
        }
        EventSnapshotResponse e = registrationSnapshot(eventId);
        validateAndEnrichSeats(e, request);
        TicketQuoteResponse quote = quote(eventId, request);
        if (quote == null)
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Ticket quote unavailable");
        UUID id;
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            id =
                    store.insert(
                            eventId,
                            attendeeId,
                            name,
                            email,
                            request,
                            quote.getTotalAmount(),
                            "PENDING",
                            quote);
        } else {
            try {
                id =
                        store.insertWithIdempotency(
                                eventId,
                                attendeeId,
                                name,
                                email,
                                request,
                                quote.getTotalAmount(),
                                quote,
                                idempotencyKey,
                                hash);
            } catch (IdempotencyClaimLostException lost) {
                // A concurrent request with the same key won the claim. Return that
                // request's order rather than surfacing the race as an HTTP 500.
                return recoverLostClaim(
                        eventId, attendeeId, name, email, request, idempotencyKey, hash);
            }
        }
        boolean priced = quote.getTotalAmount().signum() > 0;
        try {
            issue(id, eventId, attendeeId, name, email, store.items(id));
        } catch (RuntimeException failure) {
            RuntimeException reported = downstreamConflict(failure, id, idempotencyKey);
            // A timed-out issue may still have created tickets on the other side.
            releaseAfterFailure(id, failure);
            cancelAfterRollback(id);
            throw reported;
        }
        // Every booking, priced or free, takes its seats under ticket-service's lock before anything else.
        // A priced one used to stop at issue, which only checks the stock: two attendees racing for the
        // last seat both got a payment link, and the one who paid second paid for a seat that was gone.
        // A priced booking stays PENDING here; the webhook still decides when its tickets become usable.
        List<OrderTicketItemResponse> items;
        try {
            items = fulfill(id, eventId, Target.CONFIRMED, idempotencyKey);
        } catch (RuntimeException holdFailure) {
            releaseAfterFailure(id, holdFailure);
            cancelAfterRollback(id);
            throw holdFailure;
        }
        if (idempotencyKey != null && !idempotencyKey.isBlank())
            store.markIdempotency(attendeeId, idempotencyKey, "COMPLETED");
        String paymentUrl = null;
        if (priced) {
            try {
                paymentUrl = payment.authorize(
                                id,
                                attendeeId,
                                eventId,
                                e.getOrganizerId(),
                                quote.getTotalAmount(),
                                "Ticket purchase: " + e.getTitle())
                        .getPaymentUrl();
            } catch (RuntimeException paymentFailure) {
                // ticket-service already holds the seats and payment-service may still finish minting
                // a link after we gave up: release the seats, try to close the link, end the order.
                compensateFailedPaymentAuthorization(id, paymentFailure);
                cancelAfterRollback(id);
                throw paymentFailure;
            }
        }
        return detail(store.registration(id), snapshot(eventId), items, paymentUrl);
    }

    private RegistrationDetailResponse recoverLostClaim(
            UUID eventId,
            UUID attendeeId,
            String name,
            String email,
            RegisterEventRequest request,
            String key,
            String hash) {
        Map<String, Object> claim =
                store.idempotency(attendeeId, key)
                        .orElseThrow(() -> coded("IDEMPOTENCY_IN_PROGRESS"));
        if (!hash.equals(String.valueOf(claim.get("request_hash"))))
            throw coded("IDEMPOTENCY_PAYLOAD_MISMATCH");
        if (claim.get("registration_id") == null) throw coded("IDEMPOTENCY_IN_PROGRESS");
        return resolveExisting(
                eventId, attendeeId, name, email, request, claim.get("registration_id"), key);
    }

    private RegistrationDetailResponse resolveExisting(
            UUID eventId,
            UUID attendeeId,
            String name,
            String email,
            RegisterEventRequest request,
            Object registrationId,
            String key) {
        if (registrationId == null) throw coded("IDEMPOTENCY_CLAIM_INVALID");
        UUID id = UUID.fromString(String.valueOf(registrationId));
        Map<String, Object> r = store.registration(id);
        String wanted = requestHash(attendeeId, eventId, request);
        if (!wanted.equals(store.storedOrderHash(r)))
            throw coded("IDEMPOTENCY_PAYLOAD_MISMATCH");
        boolean priced = money(r.get("final_amount")).signum() > 0;
        FulfillmentStateResponse before = fulfillmentState(id, eventId, store.items(id));
        // The shortcut is only for a booking whose seats are already held; anything else goes through
        // the locked hold below before a link is handed out.
        if (priced
                && "PENDING".equals(String.valueOf(r.get("status")))
                && before.isItemsMatch() && before.isQrComplete()) {
            String url =
                    payment.authorize(id, attendeeId, eventId, snapshot(eventId).getOrganizerId(), money(r.get("final_amount")), "Ticket purchase")
                            .getPaymentUrl();
            return detail(r, snapshot(eventId), before.getTickets(), url);
        }
        List<OrderTicketItemResponse> items = fulfill(id, eventId, Target.CONFIRMED, key);
        if (key != null) store.markIdempotency(attendeeId, key, "COMPLETED");
        String url =
                priced
                                && "PENDING"
                                        .equals(
                                                String.valueOf(
                                                        store.registration(id).get("status")))
                        ? payment.authorize(id, attendeeId, eventId, snapshot(eventId).getOrganizerId(), money(r.get("final_amount")), "Ticket purchase")
                                .getPaymentUrl()
                        : null;
        return detail(store.registration(id), snapshot(eventId), items, url);
    }

    @Transactional
    public RegistrationDetailResponse confirm(UUID eventId, UUID id) {
        return confirmUnchecked(eventId, id, null);
    }

    @Transactional
    public RegistrationDetailResponse confirm(UUID eventId, UUID id, UUID attendeeId) {
        return confirmUnchecked(eventId, id, attendeeId);
    }

    @Transactional
    public RegistrationDetailResponse cancel(UUID eventId, UUID id, UUID attendeeId) {
        Map<String, Object> r = store.registration(id);
        if (!eventId.equals(r.get("event_id"))) throw nf("Registration not found for event");
        if (attendeeId != null && !attendeeId.equals(r.get("attendee_id")))
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN, "Registration belongs to another attendee");
        if (!"PENDING".equals(r.get("status")))
            throw conflict("Only pending registrations can be cancelled");

        // Read the event snapshot before mutating anything. This keeps a failed
        // event-service call from cancelling an order while unable to build its response.
        EventSnapshotResponse eventSnapshot = snapshot(eventId);

        if (store.cancel(id) == 0) {
            Map<String, Object> current = store.registration(id);
            if (!"CANCELLED".equals(current.get("status")))
                throw conflict("Registration is no longer cancellable");
        }
        List<OrderTicketItemResponse> released = releaseTickets(id);
        // The local row is terminal first: a payment-service outage must not keep an attendee trapped
        // in a pending order. The gateway call is best-effort, and the link's own expiry is the fallback.
        cancelPaymentLink(id, money(r.get("final_amount")),
                attendeeId == null ? "Registration expired" : "Registration cancelled");
        return detail(store.registration(id), eventSnapshot, released, null);
    }

    private void cancelPaymentLink(UUID registrationId, BigDecimal amount, String reason) {
        if (amount.signum() <= 0) return;
        try {
            PaymentCancellationResponse cancellation = payment.cancel(registrationId, reason);
            if (cancellation == null) return;
            if (Set.of("PAID", "NEEDS_REVIEW", "AMOUNT_MISMATCH").contains(cancellation.getStatus())) {
                // Cancellation raced a payment that had already reached the gateway. The order stays
                // cancelled, but the money now has a durable work item instead of only a log line.
                requireRefund(registrationId, amount,
                        "Payment received while the registration was being cancelled");
                log.error("REFUND REQUIRED: registration {} amount {} payment status {}",
                        registrationId, amount, cancellation.getStatus());
            } else if ("CANCEL_FAILED".equals(cancellation.getStatus())) {
                log.error("Payment link for registration {} could not be cancelled; it will expire at "
                        + "the gateway", registrationId);
            }
        } catch (RuntimeException failure) {
            log.error("Could not cancel the payment link for registration {}; it will expire at the gateway",
                    registrationId, failure);
        }
    }

    /**
     * A signed failed-payment callback ends a registration that is still waiting for money. Reusing the
     * normal cancel path keeps the release, the payment-link close, and the status transition in one
     * place; a registration that already confirmed or was already cancelled is left alone.
     */
    @Transactional
    public void cancelAfterPaymentFailure(UUID registrationId) {
        Map<String, Object> r = store.registration(registrationId);
        String status = String.valueOf(r.get("status"));
        if (!"PENDING".equals(status)) {
            log.info("payment.failed for registration {} left in state {}", registrationId, status);
            return;
        }
        cancel((UUID) r.get("event_id"), registrationId, null);
    }

    /**
     * Compensates the two remote side effects of a registration whose payment link could not be
     * created: the ticket hold is released here, before the error reaches the attendee.
     *
     * <p>The payment cancellation is best-effort: a provider that timed out may still have created a
     * link, and closing it now is cheaper than waiting for its expiry. A failure of either compensation
     * is attached to the original error, never allowed to hide it.
     */
    private void compensateFailedPaymentAuthorization(UUID registrationId, RuntimeException paymentFailure) {
        releaseAfterFailure(registrationId, paymentFailure);
        try {
            payment.cancel(registrationId, "Payment authorization failed during registration");
        } catch (RuntimeException cancelFailure) {
            paymentFailure.addSuppressed(cancelFailure);
            log.error("Could not close a possible payment link for registration {} after authorization failed; "
                    + "it will expire at the gateway", registrationId, cancelFailure);
        }
    }

    /**
     * Whatever ticket-service already issued or held for a failed booking is given back here. A failed
     * release is attached to the original error, never allowed to hide it.
     */
    private void releaseAfterFailure(UUID registrationId, RuntimeException failure) {
        try {
            releaseTickets(registrationId);
            log.warn("Released ticket inventory for registration {} after the booking failed: {}", registrationId, failure.toString());
        } catch (RuntimeException releaseFailure) {
            failure.addSuppressed(releaseFailure);
            log.error("Could not release ticket inventory for registration {} after the booking failed; "
                    + "manual cleanup is required", registrationId, releaseFailure);
        }
    }

    /**
     * Bug 12: the order row is inserted on its own transaction (REQUIRES_NEW), so the failed request's
     * rollback does not remove it -- it used to stay PENDING in the attendee's list with a payable link.
     * It is cancelled once this transaction has rolled back: cancelling inside it would be rolled back
     * too, and a new transaction started before then would wait forever on the row lock a confirmed
     * free booking still holds. If this fails, the expiry job cancels the order later.
     */
    private void cancelAfterRollback(UUID registrationId) {
        Runnable cancel = () -> {
            try {
                if (store.cancelAbandoned(registrationId) == 1)
                    log.warn("Cancelled registration {} after the booking failed", registrationId);
            } catch (RuntimeException failure) {
                log.error("Could not cancel registration {} after the booking failed; the expiry job will",
                        registrationId, failure);
            }
        };
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            cancel.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                cancel.run();
            }
        });
    }

    private RegistrationDetailResponse confirmUnchecked(UUID eventId, UUID id, UUID attendeeId) {
        Map<String, Object> r = store.registration(id);
        if (!eventId.equals(r.get("event_id"))) throw nf("Registration not found for event");
        if (attendeeId != null && !attendeeId.equals(r.get("attendee_id")))
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN, "Registration belongs to another attendee");
        if ("CANCELLED".equals(r.get("status")) || "REFUNDED".equals(r.get("status")))
            throw conflict("Registration is not payable");
        List<OrderTicketItemResponse> items = fulfill(id, eventId, Target.CONFIRMED, null);
        return detail(store.registration(id), snapshot(eventId), items, null);
    }

    private List<OrderTicketItemResponse> fulfill(
            UUID id, UUID eventId, Target target, String key) {
        List<TicketSelectionRequest> lines = store.items(id);
        FulfillmentStateResponse state = repaired(id, eventId, lines, key);
        state = prepared(id, eventId, lines, state, key);
        Map<String, Object> current = store.registration(id);
        // Money moves only when the gateway's webhook has been verified, so a priced booking stops
        // here: inventory and QR are committed, but the tickets stay unusable and the registration
        // stays PENDING until completeAfterPayment runs. A free booking has nothing to wait for.
        if (!"CONFIRMED".equals(current.get("status"))) {
            if (money(current.get("final_amount")).signum() > 0) return state.getTickets();
            activateTickets(id);
            state = fulfillmentState(id, eventId, lines);
        }
        if (!converged(state, "CONFIRMED")) throw review(id, key);
        if ("CONFIRMED".equals(current.get("status"))) {
            if (converged(state, "CONFIRMED")) return state.getTickets();
            throw review(id, key);
        }
        // The status change and its registration.confirmed outbox row commit together or not at all.
        return atomically(() -> {
            int affected = store.confirm(id);
            Map<String, Object> after = store.registration(id);
            if (affected == 0 && !"CONFIRMED".equals(after.get("status"))) {
                FulfillmentStateResponse retry = fulfillmentState(id, eventId, lines);
                if (!converged(retry, String.valueOf(after.get("status")))) throw review(id, key);
                return retry.getTickets();
            }
            FulfillmentStateResponse done = fulfillmentState(id, eventId, lines);
            if (!converged(done, String.valueOf(store.registration(id).get("status"))))
                throw review(id, key);
            if (affected == 1) appendConfirmed(id, eventId, after, done);
            return done.getTickets();
        });
    }

    /** Joins the caller's transaction when there is one (confirm, payment), else opens a short one. */
    private <T> T atomically(java.util.function.Supplier<T> work) {
        return transactions == null ? work.get() : transactions.execute(status -> work.get());
    }

    /**
     * The half of confirmation a gateway owns: payment-service publishes payment.succeeded once its
     * webhook has posted the capture, and only then may the tickets become usable. Re-delivery is
     * harmless -- a booking that is no longer PENDING is skipped, and both writes are keyed on the
     * registration, so a retry after a crash between them lands on the same durable state.
     */
    @Transactional
    public void completeAfterPayment(UUID registrationId) {
        Map<String, Object> r = store.registration(registrationId);
        if ("CONFIRMED".equals(r.get("status"))) return;
        if (!"PENDING".equals(r.get("status"))) {
            // Cancelled or refunded while the money was arriving: the capture stands. A cancelled
            // registration now has a durable refund work item instead of only a log line. Retrying
            // the message cannot make the booking completable, so it is not thrown.
            if ("CANCELLED".equals(r.get("status"))) {
                BigDecimal amount = money(r.get("final_amount"));
                if (amount.signum() > 0) {
                    requireRefund(registrationId, amount,
                            "Payment received after the registration was cancelled");
                    log.error("REFUND REQUIRED: registration {} amount {} was paid after cancellation",
                            registrationId, amount);
                }
            }
            log.warn("payment.succeeded for registration {} left in state {}",
                    registrationId, r.get("status"));
            return;
        }
        UUID eventId = uuid(r.get("event_id"));
        List<TicketSelectionRequest> lines = store.items(registrationId);
        FulfillmentStateResponse state = repaired(registrationId, eventId, lines, null);
        if (state.getTickets() != null
                && state.getTickets().stream().anyMatch(t -> "CANCELLED".equals(t.getStatus()))) {
            // Bug 12: the booking failed and gave its seats back, but the link it left behind was paid.
            // Activation can never succeed and every redelivery used to throw until Kafka dropped the
            // message, leaving the money with no refund. The order ends cancelled and the money is owed.
            store.cancel(registrationId);
            BigDecimal amount = money(r.get("final_amount"));
            if (amount.signum() > 0) {
                requireRefund(registrationId, amount, "Payment received after the booking's seats were released");
                log.error("REFUND REQUIRED: registration {} amount {} was paid after its seats were released",
                        registrationId, amount);
            }
            return;
        }
        // Prepares whatever the confirm request may not have reached yet (the payment can arrive
        // before the attendee's confirm call), then re-uses the same durable state activation.
        prepared(registrationId, eventId, lines, state, null);
        activateTickets(registrationId);
        int affected = store.confirm(registrationId);
        Map<String, Object> after = store.registration(registrationId);
        FulfillmentStateResponse done = fulfillmentState(registrationId, eventId, lines);
        if (!converged(done, String.valueOf(after.get("status")))) throw review(registrationId, null);
        if (affected == 1) appendConfirmed(registrationId, eventId, after, done);
    }

    /**
     * The gateway found money for a registration that was already cancelled, but the payment could not
     * be posted as a normal ticket sale (wrong amount, or no transaction row to post against). The
     * order must stay cancelled; the only durable outcome is a refund work item.
     *
     * <p>This is separate from {@link #completeAfterPayment(UUID)} on purpose. That method may confirm a
     * PENDING booking; this one must never make a cancelled booking usable.
     */
    @Transactional
    public void refundAfterPayment(UUID registrationId, BigDecimal amount, String reason) {
        Map<String, Object> r = store.registration(registrationId);
        String status = String.valueOf(r.get("status"));
        if (!"CANCELLED".equals(status)) {
            log.warn("payment.refund-required for registration {} left in state {}", registrationId, status);
            return;
        }
        BigDecimal refund = amount != null && amount.signum() > 0 ? amount : money(r.get("final_amount"));
        if (refund.signum() <= 0) return;
        String why = reason == null || reason.isBlank()
                ? "Payment received after the registration was cancelled" : reason;
        requireRefund(registrationId, refund, why);
        log.error("REFUND REQUIRED: registration {} amount {} reason {}", registrationId, refund, why);
    }

    /**
     * The one place a refund work item is born. The escrow freeze rides the same transaction: when
     * payment-service cannot park the money, the work item rolls back with it and the message that
     * brought us here is redelivered, so a recorded refund never leaves its sale on the release path.
     * Both writes are keyed on the registration, so repeating them is harmless.
     */
    private void requireRefund(UUID registrationId, BigDecimal amount, String reason) {
        store.refundRequired(registrationId, amount, reason);
        String escrow = payment.holdForRefund(registrationId, reason);
        if ("RELEASED".equals(escrow)) {
            log.error("REFUND REQUIRED: registration {} was already paid out to the organizer; "
                    + "the refund must be recovered manually", registrationId);
        }
    }

    /**
     * The event will not happen (rejected or suspended by an admin). Orders still waiting for money are
     * cancelled the normal way -- seats back, payment link closed, a refund item if the money beat us --
     * every paid confirmed order becomes a refund item with its escrow frozen, and every confirmed order,
     * paid or free, is cancelled together with its unused tickets. Redelivery is
     * harmless: a cancelled order is no longer listed and each refund write is keyed on the registration.
     */
    @Transactional
    public void cancelForEvent(UUID eventId, String reason) {
        String why = reason == null || reason.isBlank() ? "Event cancelled" : "Event cancelled: " + reason;
        for (com.prestigeplanner.order.entity.Registration r
                : store.findByEventIdAndStatusIn(eventId, List.of("PENDING", "CONFIRMED"))) {
            BigDecimal amount = money(r.getFinalAmount());
            if ("PENDING".equals(r.getStatus())) {
                if (store.cancel(r.getId()) == 1) {
                    releaseTickets(r.getId());
                    cancelPaymentLink(r.getId(), amount, why);
                }
            } else {
                // Confirmed, paid or free: the money record comes first, then the tickets (unused ones are
                // cancelled, scanned ones stay as they are), and the booking is closed last, because a
                // redelivery only revisits bookings that are still CONFIRMED.
                if (amount.signum() > 0) requireRefund(r.getId(), amount, why);
                releaseTickets(r.getId());
                store.cancelConfirmed(r.getId(), Instant.now());
            }
        }
    }

    /** Re-creates missing tickets so the caller can tell whether the registration is fulfilled. */
    private FulfillmentStateResponse repaired(
            UUID id, UUID eventId, List<TicketSelectionRequest> lines, String key) {
        FulfillmentStateResponse state = fulfillmentState(id, eventId, lines);
        if (!state.isItemsMatch()) {
            try {
                repair(id, eventId, lines);
            } catch (RuntimeException ex) {
                throw downstreamConflict(ex, id, key);
            }
            state = fulfillmentState(id, eventId, lines);
        }
        if (!state.isItemsMatch()) throw review(id, key);
        return state;
    }

    /** Inventory and QR must both exist before a ticket can be activated. */
    private FulfillmentStateResponse prepared(
            UUID id, UUID eventId, List<TicketSelectionRequest> lines,
            FulfillmentStateResponse state, String key) {
        if (!state.isQrComplete()) {
            try {
                prepareTickets(id, registrationSnapshot(eventId).getMaxAttendees());
            } catch (RuntimeException ex) {
                throw downstreamConflict(ex, id, key);
            }
            state = fulfillmentState(id, eventId, lines);
        }
        if (!state.isItemsMatch() || !state.isQrComplete()) throw review(id, key);
        return state;
    }

    private void appendConfirmed(
            UUID id, UUID eventId, Map<String, Object> after, FulfillmentStateResponse done) {
        EventSnapshotResponse eventSnapshot = snapshot(eventId);
        var message = new RegistrationConfirmedEvent(
                id,
                new RegistrationConfirmedEvent.Attendee(
                        uuid(after.get("attendee_id")),
                        Objects.toString(after.get("attendee_email"), null),
                        Objects.toString(after.get("attendee_name"), null)),
                new RegistrationConfirmedEvent.Organizer(
                        eventSnapshot == null ? null : eventSnapshot.getOrganizerId()),
                new RegistrationConfirmedEvent.EventSnapshot(
                        eventId,
                        eventSnapshot == null ? null : eventSnapshot.getTitle(),
                        eventSnapshot == null ? null : eventSnapshot.getStartDate(),
                        eventSnapshot == null ? null : eventSnapshot.getVenue(),
                        eventSnapshot == null ? null : eventSnapshot.getAddress()),
                money(after.get("final_amount")),
                done.getTickets().stream()
                        .map(RegistrationConfirmedEvent::ticket)
                        .toList());
        store.outbox(
                UUID.randomUUID(),
                id,
                "registration.confirmed",
                message.toPayload(),
                UUID.randomUUID().toString(),
                "prestige-planner.order.events.v1");
    }

    private static UUID uuid(Object value) {
        return value instanceof UUID id ? id : UUID.fromString(String.valueOf(value));
    }

    private RuntimeException downstreamConflict(RuntimeException ex, UUID id, String key) {
        if (ex instanceof RestClientResponseException failure
                && failure.getStatusCode().value() == HttpStatus.CONFLICT.value()) {
            if (key != null)
                store.markIdempotency(
                        (UUID) store.registration(id).get("attendee_id"), key, "REQUIRES_REVIEW");
            return ticketConflict(failure);
        }
        return ex;
    }

    /**
     * Re-emits the failure ticket-service reported instead of labelling every downstream
     * rejection the same way.
     *
     * <p>Spec §4.4: a 4xx whose body names a code is re-emitted with that code *and* that
     * status, so the frontend can tell which limit the attendee hit. {@code quote} answers 404
     * when the ticket type no longer exists and 400 when it belongs to another event, and
     * reporting either as 502 would blame the dependency for the caller's own selection.
     * A 5xx, or a body we cannot read, is the genuine dependency failure.
     */
    private RuntimeException ticketConflict(RestClientResponseException failure) {
        JsonNode body = errorBody(failure.getResponseBodyAsString());
        if (body != null
                && body.path("code").isTextual()
                && failure.getStatusCode().is4xxClientError()) {
            String code = body.get("code").asText();
            Map<String, Object> fields = new LinkedHashMap<>();
            if (body.path("seatKeys").isArray()) {
                List<String> keys = new ArrayList<>();
                body.path("seatKeys").forEach(n -> keys.add(n.asText()));
                fields.put("seatKeys", keys);
            }
            if (body.path("seatLabels").isArray()) {
                List<String> labels = new ArrayList<>();
                body.path("seatLabels").forEach(n -> labels.add(n.asText()));
                fields.put("seatLabels", labels);
            }
            return new OrderApiException(
                    code, failure.getStatusCode(), body.path("message").asText(code), failure, fields);
        }
        return new ResponseStatusException(
                HttpStatus.BAD_GATEWAY,
                "Ticket service rejected the request with status "
                        + failure.getStatusCode().value(),
                failure);
    }

    private void validateAndEnrichSeats(EventSnapshotResponse eventSnapshot, RegisterEventRequest request) {
        if (eventSnapshot == null || eventSnapshot.getSeatMap() == null || eventSnapshot.getSeatMap().isNull()) {
            return;
        }
        JsonNode seatsNode = eventSnapshot.getSeatMap().path("seats");
        if (!seatsNode.isArray() || seatsNode.isEmpty()) {
            return;
        }
        Map<String, JsonNode> byKey = new HashMap<>();
        for (JsonNode seat : seatsNode) {
            String key = seat.path("seatKey").asText("").trim();
            if (!key.isEmpty()) byKey.put(key, seat);
        }
        if (byKey.isEmpty()) return;
        if (request.getTickets() == null || request.getTickets().isEmpty()) {
            throw new OrderApiException("SEAT_SELECTION_REQUIRED", HttpStatus.BAD_REQUEST,
                    "Sự kiện này yêu cầu chọn vị trí ghế trên sơ đồ");
        }
        Set<String> seen = new HashSet<>();
        for (TicketSelectionRequest line : request.getTickets()) {
            List<String> keys = line.getSeatKeys();
            if (keys == null || keys.isEmpty()) {
                throw new OrderApiException("SEAT_SELECTION_REQUIRED", HttpStatus.BAD_REQUEST,
                        "Sự kiện này yêu cầu chọn vị trí ghế trên sơ đồ");
            }
            if (keys.size() != line.getQuantity()) {
                throw new OrderApiException("SEAT_COUNT_MISMATCH", HttpStatus.BAD_REQUEST,
                        "Số lượng ghế đã chọn không khớp với số lượng vé");
            }
            Map<String, String> labels = new LinkedHashMap<>();
            for (String rawKey : keys) {
                String key = rawKey == null ? "" : rawKey.trim();
                if (key.isEmpty() || !seen.add(key)) {
                    throw new OrderApiException("SEAT_INVALID", HttpStatus.BAD_REQUEST,
                            "Danh sách ghế chọn không hợp lệ hoặc bị trùng");
                }
                JsonNode seat = byKey.get(key);
                if (seat == null) {
                    throw new OrderApiException("SEAT_INVALID", HttpStatus.BAD_REQUEST,
                            "Ghế " + key + " không tồn tại trên sơ đồ sự kiện");
                }
                String status = seat.path("status").asText("AVAILABLE");
                if ("BROKEN".equalsIgnoreCase(status) || "BLOCKED".equalsIgnoreCase(status)) {
                    throw new OrderApiException("SEAT_UNAVAILABLE", HttpStatus.CONFLICT,
                            "Ghế " + seat.path("label").asText(key) + " hiện không mở bán");
                }
                if (seat.hasNonNull("ticketTypeId")) {
                    String assignedTier = seat.path("ticketTypeId").asText("").trim();
                    if (!assignedTier.isEmpty() && line.getTicketTypeId() != null
                            && !assignedTier.equalsIgnoreCase(line.getTicketTypeId().toString())) {
                        throw new OrderApiException("SEAT_TIER_MISMATCH", HttpStatus.BAD_REQUEST,
                                "Ghế " + seat.path("label").asText(key) + " không thuộc hạng vé đã chọn");
                    }
                }
                labels.put(key, seat.path("label").asText(key));
            }
            line.setSeatLabels(labels);
        }
    }

    private static JsonNode errorBody(String body) {
        try {
            return JSON.readTree(body);
        } catch (Exception unreadable) {
            return null;
        }
    }

    private ResponseStatusException review(UUID id, String key) {
        if (key != null) {
            Map<String, Object> r = store.registration(id);
            store.markIdempotency((UUID) r.get("attendee_id"), key, "REQUIRES_REVIEW");
        }
        return coded("TICKET_ISSUANCE_PAYLOAD_MISMATCH");
    }

    private TicketQuoteResponse quote(UUID eventId, RegisterEventRequest request) {
        try {
            return ticket.post()
                    .uri("/api/v1/internal/ticket-types/quote")
                    .header("X-Service-Token", token)
                    .body(new TicketQuoteRequest(eventId, request.getTickets()))
                    .retrieve()
                    .body(TicketQuoteResponse.class);
        } catch (RestClientResponseException rejected) {
            throw ticketConflict(rejected);
        }
    }

    private FulfillmentStateResponse fulfillmentState(
            UUID id, UUID eventId, List<TicketSelectionRequest> lines) {
        Map<String, Object> raw =
                ticket.post()
                        .uri("/api/v1/internal/tickets/fulfillment-state")
                        .header("X-Service-Token", token)
                        .body(new FulfillmentStateRequest(id, eventId, lines))
                        .retrieve()
                        .body(Map.class);
        return new FulfillmentStateResponse(
                Boolean.TRUE.equals(raw.get("itemsMatch")),
                Boolean.TRUE.equals(raw.get("qrComplete")),
                ticketsFrom((List<?>) raw.get("tickets")));
    }

    private void repair(UUID id, UUID eventId, List<TicketSelectionRequest> lines) {
        Map<String, Object> registration = store.registration(id);
        ticket.post()
                .uri("/api/v1/internal/tickets/repair-issue")
                .header("X-Service-Token", token)
                .body(
                        new RepairIssueRequest(
                                id,
                                eventId,
                                lines,
                                text(registration, "attendee_name"),
                                text(registration, "attendee_email"),
                                null))
                .retrieve()
                .body(List.class);
    }

    private void issue(
            UUID id,
            UUID eventId,
            UUID attendeeId,
            String name,
            String email,
            List<TicketSelectionRequest> lines) {
        ticket.post()
                .uri("/api/v1/internal/tickets/issue")
                .header("X-Service-Token", token)
                .body(
                        new IssueTicketRequest(
                                id, eventId, attendeeId, name, email, null, lines, false))
                .retrieve()
                .body(List.class);
    }

    private void prepareTickets(UUID id, Integer maxAttendees) {
        ticket.post()
                .uri(builder -> {
                    builder.path("/api/v1/internal/tickets/{id}/prepare");
                    if (maxAttendees != null) builder.queryParam("maxAttendees", maxAttendees);
                    return builder.build(id);
                })
                .header("X-Service-Token", token)
                .retrieve()
                .body(List.class);
    }

    private void activateTickets(UUID id) {
        ticket.post()
                .uri("/api/v1/internal/tickets/{id}/activate", id)
                .header("X-Service-Token", token)
                .retrieve()
                .body(List.class);
    }

    private List<OrderTicketItemResponse> releaseTickets(UUID id) {
        List<?> body = ticket.post()
                .uri("/api/v1/internal/tickets/{id}/release", id)
                .header("X-Service-Token", token)
                .retrieve()
                .body(List.class);
        return ticketsFrom(body);
    }

    public RegistrationDetailResponse detail(
            Map<String, Object> r,
            EventSnapshotResponse e,
            List<OrderTicketItemResponse> items,
            String paymentUrl) {
        return new RegistrationDetailResponse(
                (UUID) r.get("id"),
                (String) r.get("order_number"),
                (UUID) r.get("event_id"),
                e == null ? null : e.getTitle(),
                e == null ? null : e.getStartDate(),
                e == null ? null : e.getEndDate(),
                e == null ? null : e.getVenue(),
                e == null ? null : e.getCategory(),
                e == null ? null : e.getBannerUrl(),
                (UUID) r.get("attendee_id"),
                text(r, "attendee_name"),
                text(r, "attendee_email"),
                String.valueOf(r.get("status")),
                money(r.get("total_amount")),
                money(r.get("discount_amount")),
                money(r.get("final_amount")),
                (String) r.get("coupon_code"),
                (String) r.get("notes"),
                instant(r.get("confirmed_at")),
                instant(r.get("cancelled_at")),
                instant(r.get("created_at")),
                items,
                paymentUrl,
                e == null ? null : e.getSlug());
    }

    public RegistrationDetailResponse detail(
            UUID id,
            EventSnapshotResponse e,
            UUID attendee,
            String name,
            String email,
            List<OrderTicketItemResponse> items,
            String paymentUrl) {
        return detail(store.registration(id), e, items, paymentUrl);
    }

    public List<RegistrationDetailResponse> mine(UUID attendee) {
        return store.byAttendee(attendee).stream()
                .map(
                        r ->
                                detail(
                                        r,
                                        snapshot((UUID) r.get("event_id")),
                                        tickets((UUID) r.get("id")),
                                        null))
                .toList();
    }

    public RegistrationDetailResponse mineDetail(UUID registrationId, UUID attendee) {
        Map<String, Object> r = store.registration(registrationId);
        if (!attendee.equals(r.get("attendee_id"))) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN, "Registration belongs to another attendee");
        }
        return detail(
                r,
                snapshot((UUID) r.get("event_id")),
                tickets((UUID) r.get("id")),
                null);
    }

    /**
     * The payment link of a registration that is still waiting for payment, refreshed if the gateway has
     * closed the old one.
     *
     * <p>This is the read/refresh path an attendee needs after a reload: the registration list does not
     * carry a link, and re-posting the whole booking to get one is not something a client should have to do.
     * The payment service decides whether the stored link is live, has already been paid, or has to be
     * replaced, so this method stays a guard around it.
     */
    @Transactional
    public PaymentAuthorizationResponse paymentLink(UUID registrationId, UUID attendeeId) {
        Map<String, Object> r = store.registration(registrationId);
        if (!attendeeId.equals(r.get("attendee_id")))
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN, "Registration belongs to another attendee");
        if (!"PENDING".equals(String.valueOf(r.get("status"))))
            throw conflict("Registration is no longer awaiting payment");
        BigDecimal amount = money(r.get("final_amount"));
        if (amount.signum() <= 0) throw conflict("Registration has no payment due");
        UUID eventId = (UUID) r.get("event_id");
        EventSnapshotResponse event = snapshot(eventId);
        return payment.authorize(registrationId, attendeeId, eventId, event.getOrganizerId(), amount,
                "Ticket purchase: " + event.getTitle());
    }

    public List<RegistrationResponse> eventRegistrations(UUID eventId) {
        return eventRegistrationsUnchecked(eventId);
    }

    public List<RegistrationResponse> eventRegistrations(UUID eventId, UUID organizerId) {
        requireOwner(eventId, organizerId);
        return eventRegistrationsUnchecked(eventId);
    }

    private List<RegistrationResponse> eventRegistrationsUnchecked(UUID eventId) {
        EventSnapshotResponse e = snapshot(eventId);
        return store.byEvent(eventId).stream()
                .map(
                        r ->
                                new RegistrationResponse(
                                        (UUID) r.get("id"),
                                        (String) r.get("order_number"),
                                        eventId,
                                        e.getTitle(),
                                        (UUID) r.get("attendee_id"),
                                        text(r, "attendee_name"),
                                        text(r, "attendee_email"),
                                        String.valueOf(r.get("status")),
                                        money(r.get("total_amount")),
                                        money(r.get("final_amount")),
                                        instant(r.get("created_at"))))
                .toList();
    }

    public RegistrationDetailResponse eventDetail(UUID eventId, UUID id) {
        return eventDetailUnchecked(eventId, id);
    }

    public RegistrationDetailResponse eventDetail(UUID eventId, UUID id, UUID organizerId) {
        requireOwner(eventId, organizerId);
        return eventDetailUnchecked(eventId, id);
    }

    private RegistrationDetailResponse eventDetailUnchecked(UUID eventId, UUID id) {
        Map<String, Object> r = store.registration(id);
        if (!eventId.equals(r.get("event_id"))) throw nf("Registration not found for event");
        return detail(r, snapshot(eventId), tickets(id), null);
    }

    public OrderMetricsResponse metrics(UUID eventId) {
        return store.metrics(eventId);
    }

    public OrderMetricsResponse metrics(UUID eventId, UUID organizerId) {
        requireOwner(eventId, organizerId);
        return metrics(eventId);
    }

    public OrderReportResponse report(UUID eventId) {
        return new OrderReportResponse(
                eventId,
                "Order",
                metrics(eventId),
                store.reportRegistrations(eventId),
                store.reportItems(eventId));
    }

    public OrderReportResponse report(UUID eventId, UUID organizerId) {
        requireOwner(eventId, organizerId);
        return report(eventId);
    }

    private EventSnapshotResponse registrationSnapshot(UUID id) {
        EventSnapshotResponse e = snapshot(id);
        if (e == null
                || !"PUBLISHED".equals(e.getStatus())
                || Boolean.FALSE.equals(e.getIsSalesActive()))
            throw conflict("Event is not available for registration");
        Instant now = Instant.now();
        if (e.getRegistrationDeadline() != null && !now.isBefore(e.getRegistrationDeadline()))
            throw conflict("Registration deadline has passed");
        if (e.getStartDate() != null && !now.isBefore(e.getStartDate()))
            throw conflict("Event has already started");
        return e;
    }

    private EventSnapshotResponse snapshot(UUID id) {
        return event.get()
                .uri("/api/v1/internal/events/{id}/ownership", id)
                .header("X-Service-Token", eventToken)
                .retrieve()
                .body(EventSnapshotResponse.class);
    }

    private void requireOwner(UUID eventId, UUID organizerId) {
        EventSnapshotResponse e;
        try {
            e = snapshot(eventId);
        } catch (RuntimeException ex) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_GATEWAY, "Event ownership unavailable", ex);
        }
        if (e == null)
            throw new ResponseStatusException(
                    HttpStatus.BAD_GATEWAY, "Event ownership unavailable");
        if (!organizerId.equals(e.getOrganizerId()))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Organizer does not own event");
    }

    private List<OrderTicketItemResponse> tickets(UUID id) {
        List<?> body =
                ticket.get()
                        .uri(
                                u ->
                                        u.path("/api/v1/internal/tickets")
                                                .queryParam("registrationId", id)
                                                .build())
                        .header("X-Service-Token", token)
                        .retrieve()
                        .body(List.class);
        return ticketsFrom(body);
    }

    @SuppressWarnings("unchecked")
    private List<OrderTicketItemResponse> ticketsFrom(List<?> body) {
        if (body == null) return List.of();
        return body.stream().map(x -> ticketItem((Map<String, Object>) x)).toList();
    }

    public static OrderTicketItemResponse ticketItem(Map<String, Object> m) {
        return new OrderTicketItemResponse(
                UUID.fromString(String.valueOf(m.get("id"))),
                String.valueOf(m.get("ticketCode")),
                (String) m.get("ticketTypeName"),
                m.get("ticketPrice") == null
                        ? BigDecimal.ZERO
                        : new BigDecimal(String.valueOf(m.get("ticketPrice"))),
                String.valueOf(m.get("status")),
                (String) m.get("qrCodeToken"),
                (String) m.get("qrImageUrl"),
                instant(m.get("checkedInAt")),
                (String) m.get("holderName"),
                (String) m.get("holderEmail"),
                (String) m.get("seatKey"),
                (String) m.get("seatLabel"));
    }

    private static String requestHash(UUID attendeeId, UUID eventId, RegisterEventRequest request) {
        try {
            return CanonicalTicketLines.orderHash(
                    attendeeId,
                    eventId,
                    request.getTickets(),
                    request.getCouponCode(),
                    request.getNotes());
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage(), e);
        }
    }

    private static boolean converged(FulfillmentStateResponse s, String status) {
        return s.isItemsMatch() && s.isQrComplete() && "CONFIRMED".equals(status)
                && !s.getTickets().isEmpty()
                && s.getTickets().stream().allMatch(t -> Set.of("ACTIVE", "USED").contains(t.getStatus()));
    }

    private static BigDecimal money(Object x) {
        return x == null
                ? BigDecimal.ZERO
                : (x instanceof BigDecimal b ? b : new BigDecimal(String.valueOf(x)));
    }

    private static String text(Map<String, Object> m, String k) {
        return m.get(k) == null ? null : String.valueOf(m.get(k));
    }

    private static Instant instant(Object x) {
        if (x instanceof java.sql.Timestamp t) return t.toInstant();
        if (x instanceof Instant i) return i;
        if (x instanceof String s)
            try {
                return Instant.parse(s);
            } catch (Exception ignored) {
            }
        return null;
    }

    private static ResponseStatusException conflict(String x) {
        return new ResponseStatusException(HttpStatus.CONFLICT, x);
    }

    /** A conflict whose stable code is also its text, e.g. the idempotency states. */
    private static ResponseStatusException coded(String code) {
        return new OrderApiException(code, HttpStatus.CONFLICT, code);
    }

    private static ResponseStatusException nf(String x) {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, x);
    }
}
