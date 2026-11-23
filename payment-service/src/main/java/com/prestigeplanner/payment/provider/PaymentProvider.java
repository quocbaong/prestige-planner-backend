package com.prestigeplanner.payment.provider;

import java.math.BigDecimal;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * The payment service's whole view of a payment gateway: create a payment, and answer whether a webhook
 * really came from that gateway.
 *
 * <p>{@code verifyWebhook} has no {@code default} on purpose. A default that returned a valid verdict
 * would make "forgot to implement verification" the quiet choice — the provider would still be
 * registered, still accept webhooks, and still mark money as arrived. Making the compiler demand an
 * answer is the point of the port.
 */
public interface PaymentProvider {
    PaymentAuthorization authorize(UUID registrationId, UUID userId, UUID eventId, UUID organizerId,
                                   BigDecimal amount, String description);

    /**
     * Creates the link under a code the caller has already reserved locally. Providers that can only
     * derive the code themselves fall back to the ordinary overload.
     */
    default PaymentAuthorization authorize(UUID registrationId, UUID userId, UUID eventId, UUID organizerId,
                                           BigDecimal amount, String description, String providerOrderCode) {
        return authorize(registrationId, userId, eventId, organizerId, amount, description);
    }

    /**
     * Creates a replacement link under a new order code when the previous one can no longer be paid.
     *
     * <p>A gateway keys a payment by its order code and keeps that code after the link closes, so a dead
     * link cannot be revived and its code cannot be reused. The abandoned code is passed so the replacement
     * is derived deterministically: two retries of the same dead link must reach the same replacement rather
     * than minting two.
     *
     * <p>The default refuses rather than falling back to {@code authorize}: silently reusing the dead code
     * is exactly the duplicate-order 500 this method exists to remove. A provider that cannot replace a link
     * says so the moment a retry needs one.
     */
    default PaymentAuthorization replace(UUID registrationId, UUID userId, UUID eventId, UUID organizerId,
                                         BigDecimal amount, String description, String abandonedOrderCode) {
        throw new UnsupportedOperationException(providerName() + " cannot replace a payment link");
    }

    /** Replacement under a code the caller has already reserved locally. */
    default PaymentAuthorization replace(UUID registrationId, UUID userId, UUID eventId, UUID organizerId,
                                         BigDecimal amount, String description, String abandonedOrderCode,
                                         String providerOrderCode) {
        return replace(registrationId, userId, eventId, organizerId, amount, description, abandonedOrderCode);
    }

    default PaymentAuthorization authorize(UUID registrationId, UUID userId, UUID eventId, UUID organizerId,
                                           BigDecimal amount, String description, String providerOrderCode,
                                           PaymentContext context) {
        return authorize(registrationId, userId, eventId, organizerId, amount, description, providerOrderCode);
    }

    default PaymentAuthorization replace(UUID registrationId, UUID userId, UUID eventId, UUID organizerId,
                                         BigDecimal amount, String description, String abandonedOrderCode,
                                         String providerOrderCode, PaymentContext context) {
        return replace(registrationId, userId, eventId, organizerId, amount, description, abandonedOrderCode, providerOrderCode);
    }

    /**
     * The gateway's id for the link this registration is about to create.
     *
     * <p>It exists so the authorisation row can be committed before the gateway call. Without it, a
     * database failure after {@code create} would leave a payable link with no local row for the
     * callback to map back to. A provider whose code is only known after creation cannot support the
     * intent-first flow and says so.
     *
     * @param abandonedOrderCode the dead link being replaced, or null/blank for a first link
     */
    default String prepareOrderCode(UUID registrationId, String abandonedOrderCode) {
        throw new UnsupportedOperationException(providerName() + " cannot prepare an order code");
    }

    /**
     * A retry for the case where the first code is already used by another registration. Attempt zero is
     * the normal code; later attempts must produce a different deterministic code.
     */
    default String prepareOrderCode(UUID registrationId, String abandonedOrderCode, int attempt) {
        return prepareOrderCode(registrationId, abandonedOrderCode);
    }

    /**
     * Closes a live link so the payer can no longer send money for an order that is gone.
     *
     * <p>A gateway that cannot cancel says so rather than pretending the link is dead: the caller then
     * keeps the authorisation pending, and the link's own expiry remains the fallback. A missing link is
     * not an error; there is nothing left to cancel.
     *
     * @param providerOrderCode the gateway's id for the payment link
     * @param reason a short reason recorded by the gateway, if it keeps one
     * @throws IllegalStateException when the gateway could not be asked or refused to cancel a live link
     */
    default void cancel(String providerOrderCode, String reason) {
        throw new UnsupportedOperationException(providerName() + " cannot cancel a payment link");
    }

    /**
     * @param rawBody the request body exactly as it arrived, before anything on our side has parsed it
     * @param headers the request headers; a gateway that signs in a header reads them here, a gateway
     *                that signs inside the body (PayOS) ignores them
     * @return a verdict, never {@code null}; a refusal carries a reason and no event fields
     */
    WebhookVerification verifyWebhook(String rawBody, Map<String, String> headers);

    /**
     * What the gateway says about a payment it already holds, or empty when it holds no such payment.
     *
     * <p>Also has no {@code default}, for the same reason as {@code verifyWebhook}: a provider that quietly
     * answered "no such payment" would disable the reconciliation that exists for the case where the webhook
     * never arrived, and it would do so silently.
     *
     * @param providerOrderCode the gateway's own id for the payment, as returned by {@code authorize}
     * @throws IllegalStateException when the gateway could not be asked at all — a failed call must be
     *         retried later, not mistaken for "this payment does not exist"
     */
    Optional<Snapshot> inspect(String providerOrderCode);

    String providerName();

    /**
     * What a gateway itself says about a payment it already holds, asked with the reference {@code authorize}
     * returned.
     *
     * <p>It exists because the webhook is not guaranteed to arrive. A gateway retries a delivery, but a gateway
     * restart, a 502 from the tunnel, or this service being killed at the wrong moment all end the same way: the
     * payer's money left their bank and no callback ever reached the ledger. Asking the gateway is the only
     * honest answer to "did this payment happen?" — the local row cannot know.
     *
     * <p>{@code settlementReference} is the gateway's id for the transfer that completed the payment, which is
     * the same value its webhook carries. Settling from a snapshot therefore writes the same
     * {@code (provider, providerEventId)} receipt the webhook would have written, so the two paths collapse into
     * one ledger movement instead of racing.
     */
    record Snapshot(String state, BigDecimal amountPaid, String settlementReference) {

        /** The gateway has the money. */
        public static final String PAID = "PAID";

        /** The link is live and unpaid: nothing to post, and nothing to give up on yet. */
        public static final String PENDING = "PENDING";

        /** The link ran out of time without being paid. */
        public static final String EXPIRED = "EXPIRED";

        /** The link was cancelled without being paid. */
        public static final String CANCELLED = "CANCELLED";

        /** The gateway gave up on the payment without the money arriving. */
        public static final String FAILED = "FAILED";
    }
}
