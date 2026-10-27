package com.prestigeplanner.payment.service;

import com.prestigeplanner.payment.entity.PaymentAuthorization;
import com.prestigeplanner.payment.provider.PaymentProvider;
import com.prestigeplanner.payment.provider.PaymentProviderService;
import com.prestigeplanner.payment.provider.PaymentProvider.Snapshot;
import com.prestigeplanner.payment.repository.PaymentAuthorizationRepository;
import com.prestigeplanner.payment.service.PaymentWebhookService.Outcome;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

/**
 * The safety net under the webhook.
 *
 * <p>Every payment this platform settles is settled by a callback, and a callback is the one message that
 * has no retry on our side: if the gateway cannot reach us — a restart, a 502 from the tunnel, a connection
 * pool that blipped at the wrong moment — the delivery is retried by PayOS for a while and then abandoned.
 * The local row stays {@code PENDING} forever, order-service cancels the abandoned registration on its own
 * timer, and the payer's money sits at the gateway with nothing here recording that it arrived.
 *
 * <p>There is a second, narrower version of the same loss. Cancellation can win the race locally while a
 * transfer is already in flight. The row becomes {@code CANCELLED}, so the "unsettled PENDING" query stops
 * looking at it; then the paid callback is lost, and the cancelled row silently hides captured money. A
 * terminal status is therefore not the end of reconciliation. It is the start of a bounded retry schedule:
 * after the gateway gives a definitive answer — no money, or money settled and handed to order-service —
 * the row gets {@code reconciled_at}. Until then it stays in the queue, because a refund obligation does
 * not expire.
 *
 * <p>The retry is deliberately not a fixed one- or two-day window. Five minutes, one hour, then daily are
 * cadence choices, not a business deadline. A row that is still ambiguous after a month is still asked
 * about; the cadence only keeps the gateway from being called every minute forever.
 */
@Component
@ConditionalOnProperty(name = "prestigeplanner.payment.persistence-enabled", havingValue = "true")
public class PaymentReconciliationJob {
    private static final Logger log = LoggerFactory.getLogger(PaymentReconciliationJob.class);

    private final PaymentAuthorizationRepository authorizations;
    private final PaymentProviderService providers;
    private final PaymentWebhookService webhooks;
    private final long graceMinutes;
    private final int batchSize;
    private final long firstRetryMinutes;
    private final long secondRetryMinutes;
    private final long dailyRetryMinutes;

    public PaymentReconciliationJob(
            PaymentAuthorizationRepository authorizations,
            PaymentProviderService providers,
            PaymentWebhookService webhooks,
            @Value("${prestigeplanner.payment.reconciliation-grace-minutes:5}") long graceMinutes,
            @Value("${prestigeplanner.payment.reconciliation-batch-size:50}") int batchSize,
            @Value("${prestigeplanner.payment.reconciliation-first-retry-minutes:5}") long firstRetryMinutes,
            @Value("${prestigeplanner.payment.reconciliation-second-retry-minutes:60}") long secondRetryMinutes,
            @Value("${prestigeplanner.payment.reconciliation-daily-retry-minutes:1440}") long dailyRetryMinutes) {
        this.authorizations = authorizations;
        this.providers = providers;
        this.webhooks = webhooks;
        // A payment younger than the grace period is not missing, it is simply still being paid: the webhook
        // may be in flight, and asking the gateway about it would spend an HTTP call to learn nothing.
        this.graceMinutes = Math.max(1, graceMinutes);
        this.batchSize = Math.max(1, batchSize);
        this.firstRetryMinutes = Math.max(1, firstRetryMinutes);
        this.secondRetryMinutes = Math.max(this.firstRetryMinutes, secondRetryMinutes);
        this.dailyRetryMinutes = Math.max(this.secondRetryMinutes, dailyRetryMinutes);
    }

    /**
     * The initial delay is a property so a test can hold the scheduled thread still and call the method
     * itself; in production it is zero and the first pass runs as soon as the context is up.
     */
    @Scheduled(fixedDelayString = "${prestigeplanner.payment.reconciliation-delay-ms:60000}",
            initialDelayString = "${prestigeplanner.payment.reconciliation-initial-delay-ms:0}")
    public void reconcileUnsettledPayments() {
        Instant now = Instant.now();
        Instant cutoff = now.minus(graceMinutes, ChronoUnit.MINUTES);

        for (PaymentAuthorization authorization : authorizations.findUnsettledPending(cutoff, batchSize)) {
            reconcileSafely(authorization, false);
        }
        for (PaymentAuthorization authorization :
                authorizations.findTerminalDueForRecheck(now, cutoff, batchSize)) {
            reconcileSafely(authorization, true);
        }
    }

    /**
     * The daily settlement audit asks the gateway about every recent row that is not already settled.
     * It is the independent pass that catches a scheduler outage, a lost backoff, or a gateway that was
     * late to expose a payment. It returns the answer so the caller can log a useful report.
     */
    public Result reconcileForAudit(PaymentAuthorization authorization) {
        boolean terminal = !Snapshot.PENDING.equals(authorization.getStatus())
                && !"SUCCEEDED".equals(authorization.getStatus());
        return reconcileSafely(authorization, terminal);
    }

    private Result reconcileSafely(PaymentAuthorization authorization, boolean terminal) {
        try {
            return reconcile(authorization, terminal);
        } catch (RuntimeException failure) {
            if (terminal) scheduleTerminalRetry(authorization);
            log.warn("Could not reconcile {} payment {} for registration {}",
                    authorization.getProvider(), authorization.getProviderOrderCode(),
                    authorization.getRegistrationId(), failure);
            return Result.UNREACHABLE;
        }
    }

    private Result reconcile(PaymentAuthorization authorization, boolean terminal) {
        String orderCode = authorization.getProviderOrderCode();
        if (orderCode == null || orderCode.isBlank()) {
            if (terminal) markTerminalReconciled(authorization, "no gateway reference");
            return Result.NO_PAYMENT;
        }

        PaymentProvider provider;
        try {
            provider = providers.require(authorization.getProvider());
        } catch (RuntimeException failure) {
            if (terminal) scheduleTerminalRetry(authorization);
            log.warn("Cannot reconcile {} payment {}: provider is not available",
                    authorization.getProvider(), orderCode, failure);
            return Result.UNREACHABLE;
        }

        Snapshot snapshot;
        try {
            snapshot = provider.inspect(orderCode).orElse(null);
        } catch (RuntimeException failure) {
            if (terminal) scheduleTerminalRetry(authorization);
            log.warn("Could not reconcile {} payment {} for registration {}",
                    authorization.getProvider(), orderCode, authorization.getRegistrationId(), failure);
            return Result.UNREACHABLE;
        }

        if (snapshot == null) {
            // The gateway has no record. On a terminal row that is a definitive "nothing to refund".
            // On a PENDING row the intent was committed before the create call, so after the grace
            // period a missing link means the create never happened; close it instead of scanning it
            // every minute forever. A link PayOS creates late is still covered by the terminal recheck.
            if (terminal) {
                markTerminalReconciled(authorization, "gateway has no record");
                return Result.NO_PAYMENT;
            }
            authorizations.markStatusIfPending(authorization.getRegistrationId(), "FAILED");
            log.warn("Payment intent {} for registration {} has no gateway record; marked FAILED",
                    orderCode, authorization.getRegistrationId());
            return Result.NO_PAYMENT;
        }

        if (Snapshot.PAID.equals(snapshot.state())) {
            return settlePaid(authorization, snapshot, terminal);
        }

        if (Snapshot.PENDING.equals(snapshot.state())) {
            if (terminal) {
                // The local row says the link is dead, but the gateway still expects money. Do not
                // reopen the order; close the link again and keep the row in the safety net.
                log.error("Terminal payment {} for registration {} is still live at the gateway",
                        orderCode, authorization.getRegistrationId());
                try {
                    provider.cancel(orderCode, "Registration cancelled");
                } catch (RuntimeException failure) {
                    log.warn("Could not close still-live terminal payment {} for registration {}",
                            orderCode, authorization.getRegistrationId(), failure);
                }
                scheduleTerminalRetry(authorization);
                return Result.STILL_LIVE;
            }
            // A payment younger than the grace period is not missing, it is simply still being paid.
            return Result.STILL_LIVE;
        }

        if (terminal) {
            markTerminalReconciled(authorization, "gateway reports " + snapshot.state());
            return Result.NO_PAYMENT;
        }

        // The link is dead without being paid. Recording the gateway's verdict ends the scanning of this
        // row and leaves the reason where a person looking at the order will find it.
        authorizations.markStatus(authorization.getRegistrationId(), snapshot.state());
        log.info("Payment {} for registration {} ended {}; no money was taken",
                orderCode, authorization.getRegistrationId(), snapshot.state());
        return Result.NO_PAYMENT;
    }

    private Result settlePaid(PaymentAuthorization authorization, Snapshot snapshot, boolean terminal) {
        Outcome outcome = webhooks.settleFromGateway(authorization.getProvider(),
                settlementId(authorization, snapshot), authorization.getProviderOrderCode(),
                snapshot.amountPaid());

        if (!terminal) {
            return switch (outcome) {
                case ACCEPTED -> Result.SETTLED;
                case ALREADY_SETTLED -> Result.ALREADY_SETTLED;
                case AMOUNT_MISMATCH, NEEDS_REVIEW -> Result.UNPOSTED;
            };
        }

        // A row that was already terminal when the money was found needs a refund work item even when
        // the ledger already held the payment: the order was cancelled, so the money must go back.
        if (outcome == Outcome.ACCEPTED) {
            markTerminalReconciled(authorization, "paid and settled after cancellation");
            return Result.SETTLED;
        }

        if (outcome == Outcome.AMOUNT_MISMATCH) {
            authorizations.markStatusIfNotSucceeded(authorization.getRegistrationId(), "AMOUNT_MISMATCH");
        } else if (outcome == Outcome.NEEDS_REVIEW) {
            authorizations.markStatusIfNotSucceeded(authorization.getRegistrationId(), "NEEDS_REVIEW");
        }

        webhooks.publishRefundRequired(
                authorization.getRegistrationId(),
                authorization.getProvider(),
                settlementId(authorization, snapshot),
                authorization.getProviderOrderCode(),
                refundAmount(authorization, snapshot),
                refundReason(outcome));
        markTerminalReconciled(authorization, "money arrived after cancellation: " + outcome);
        return Result.REFUND_REQUIRED;
    }

    private void markTerminalReconciled(PaymentAuthorization authorization, String reason) {
        authorizations.markTerminalReconciled(authorization.getRegistrationId());
        log.info("Terminal payment {} for registration {} reconciled: {}",
                authorization.getProviderOrderCode(), authorization.getRegistrationId(), reason);
    }

    private void scheduleTerminalRetry(PaymentAuthorization authorization) {
        int attempts = authorization.getReconciliationAttempts();
        long minutes = attempts <= 0 ? firstRetryMinutes
                : attempts == 1 ? secondRetryMinutes : dailyRetryMinutes;
        Instant next = Instant.now().plus(minutes, ChronoUnit.MINUTES);
        authorizations.rescheduleTerminalReconciliation(authorization.getRegistrationId(), next);
        log.info("Payment {} for registration {} remains unresolved; next check at {}",
                authorization.getProviderOrderCode(), authorization.getRegistrationId(), next);
    }

    private static BigDecimal refundAmount(PaymentAuthorization authorization, Snapshot snapshot) {
        if (snapshot.amountPaid() != null && snapshot.amountPaid().signum() > 0) {
            return snapshot.amountPaid();
        }
        return authorization.getAmount();
    }

    private static String refundReason(Outcome outcome) {
        return switch (outcome) {
            case AMOUNT_MISMATCH -> "Payment received after cancellation with an amount mismatch";
            case NEEDS_REVIEW -> "Payment received after cancellation but could not be posted";
            case ALREADY_SETTLED -> "Payment already settled after the registration was cancelled";
            case ACCEPTED -> "Payment received after the registration was cancelled";
        };
    }

    /**
     * The gateway's own id for the settlement, because that is what makes this write and a late webhook for
     * the same transfer collapse into one receipt row. The fallback only covers a paid link with no transfer
     * on it, which the gateway's own API does not produce; it is still derived from the order code rather
     * than random, so a repeated pass cannot post twice.
     */
    private static String settlementId(PaymentAuthorization authorization, Snapshot snapshot) {
        String reference = snapshot.settlementReference();
        if (reference != null && !reference.isBlank()) return reference;
        return "reconciled:" + authorization.getProvider() + ":" + authorization.getProviderOrderCode();
    }

    /** What one pass concluded; the audit job uses this to report the state of the safety net. */
    public enum Result {
        SETTLED,
        ALREADY_SETTLED,
        REFUND_REQUIRED,
        NO_PAYMENT,
        STILL_LIVE,
        UNPOSTED,
        UNREACHABLE,
        UNKNOWN
    }
}
