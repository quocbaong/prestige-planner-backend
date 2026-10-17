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

    /** The gateway refused this webhook. {@code reason} is for the log, never for the HTTP response. */
    public static WebhookVerification invalid(String reason) {
        return new WebhookVerification(false, null, null, null, null, reason);
    }

    public static WebhookVerification valid(String providerEventId, String orderCode, BigDecimal amount,
                                            String status) {
        return new WebhookVerification(true, providerEventId, orderCode, amount, status, null);
    }
}
