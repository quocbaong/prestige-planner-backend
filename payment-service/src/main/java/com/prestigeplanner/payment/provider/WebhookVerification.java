package com.prestigeplanner.payment.provider;

import java.math.BigDecimal;

/**
 * What a gateway's webhook said, after that gateway's own signature rule has been applied: either the
 * normalised event, or the reason the webhook was refused.
 *
 * <p>Deliberately not a {@code boolean}. The caller has to insert a row keyed by
 * {@code (provider, providerEventId)} and post a ledger entry keyed by {@code orderCode}, so a bare
 * yes/no would force it to parse the body a second time — a second parser over attacker-supplied bytes,
 * which is exactly where a forged webhook would get back in.
 *
 * <p>{@code providerEventId} is the <em>gateway's</em> id for the event, not ours; it is the only thing
 * that makes a delivered-twice webhook collapse into one entry. {@code orderCode} is the gateway's id
 * for the <em>payment</em>, and is the key the caller stored when it created the payment link.
 */
public record WebhookVerification(boolean valid, String providerEventId, String orderCode,
                                  BigDecimal amount, String status, String failureReason) {

    /** The gateway says the money arrived. */
    public static final String PAID = "PAID";

    /** The gateway says the payment did not complete. */
    public static final String FAILED = "FAILED";

    /**
     * A reachability probe the gateway sends while registering the webhook URL. It is signed like a real
     * delivery but carries no transaction, so it is acknowledged without writing anything.
     */
    public static final String PING = "PING";

    /**
     * A correctly signed delivery old enough to be PayOS's fixed registration sample. It is acknowledged
     * without posting, but the caller records it for audit so a real late payment is not invisible.
     */
    public static final String STALE = "STALE";

    /** The gateway refused this webhook. {@code reason} is for the log, never for the HTTP response. */
    public static WebhookVerification invalid(String reason) {
        return new WebhookVerification(false, null, null, null, null, reason);
    }

    public static WebhookVerification valid(String providerEventId, String orderCode, BigDecimal amount,
                                            String status) {
        return new WebhookVerification(true, providerEventId, orderCode, amount, status, null);
    }

    /** A signed body that is not a payment, such as the gateway's webhook-URL probe. */
    public static WebhookVerification acknowledged() {
        return acknowledged(PING);
    }

    public static WebhookVerification acknowledged(String status) {
        return new WebhookVerification(true, null, null, null, status, null);
    }

    /** A signed delivery that is acknowledged without posting but still has fields worth auditing. */
    public static WebhookVerification acknowledged(String status, String providerEventId, String orderCode,
                                                   BigDecimal amount) {
        return new WebhookVerification(true, providerEventId, orderCode, amount, status, null);
    }
}
