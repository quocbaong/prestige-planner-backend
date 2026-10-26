package com.prestigeplanner.payment.service;

import com.prestigeplanner.payment.entity.PaymentAuthorization;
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
 * <p>So this job asks the gateway directly about authorisations the webhook never settled. It posts through
 * {@link PaymentWebhookService#settleFromGateway the snapshot path} with the gateway's transfer reference as
 * the event id, so a delivery that arrives later — or a payment this job settles while a retry is in flight —
 * still produces exactly one ledger movement and one {@code payment.succeeded}.
 *
 * <p>Gated on persistence for the same reason as the webhook: without rows there is nothing to reconcile.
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

    public PaymentReconciliationJob(
            PaymentAuthorizationRepository authorizations,
            PaymentProviderService providers,
            PaymentWebhookService webhooks,
            @Value("${prestigeplanner.payment.reconciliation-grace-minutes:5}") long graceMinutes,
            @Value("${prestigeplanner.payment.reconciliation-batch-size:50}") int batchSize) {
        this.authorizations = authorizations;
        this.providers = providers;
        this.webhooks = webhooks;
        // A payment younger than the grace period is not missing, it is simply still being paid: the webhook
        // may be in flight, and asking the gateway about it would spend an HTTP call to learn nothing.
        this.graceMinutes = Math.max(1, graceMinutes);
        this.batchSize = Math.max(1, batchSize);
    }

    /**
     * The initial delay is a property so a test can hold the scheduled thread still and call the method
     * itself; in production it is zero and the first pass runs as soon as the context is up.
     */
    @Scheduled(fixedDelayString = "${prestigeplanner.payment.reconciliation-delay-ms:60000}",
            initialDelayString = "${prestigeplanner.payment.reconciliation-initial-delay-ms:0}")
    public void reconcileUnsettledPayments() {
        Instant cutoff = Instant.now().minus(graceMinutes, ChronoUnit.MINUTES);
        List<PaymentAuthorization> unsettled = authorizations.findUnsettledPending(cutoff, batchSize);
        for (PaymentAuthorization authorization : unsettled) {
            try {
                reconcile(authorization);
            } catch (RuntimeException failure) {
                // Stays PENDING so the next pass retries. A gateway that was briefly unreachable is not a
                // payment that did not happen, and writing that conclusion down would be worse than waiting.
                log.warn("Could not reconcile {} payment {} for registration {}",
                        authorization.getProvider(), authorization.getProviderOrderCode(),
                        authorization.getRegistrationId(), failure);
            }
        }
    }

    private void reconcile(PaymentAuthorization authorization) {
        Snapshot snapshot = providers.require(authorization.getProvider())
                .inspect(authorization.getProviderOrderCode())
                .orElse(null);
        if (snapshot == null || Snapshot.PENDING.equals(snapshot.state())) {
            // PayOS does not know this order code, or still expects the payer: either way there is nothing
            // to post and nothing to close.
            return;
        }
        if (Snapshot.PAID.equals(snapshot.state())) {
            Outcome outcome = webhooks.settleFromGateway(authorization.getProvider(),
                    settlementId(authorization, snapshot), authorization.getProviderOrderCode(),
                    snapshot.amountPaid());
            if (outcome == Outcome.ACCEPTED) {
                log.info("Reconciled payment {} for registration {} the webhook never delivered",
                        authorization.getProviderOrderCode(), authorization.getRegistrationId());
            } else if (outcome == Outcome.ALREADY_SETTLED) {
                log.info("Payment {} for registration {} was already in the ledger",
                        authorization.getProviderOrderCode(), authorization.getRegistrationId());
            } else if (outcome == Outcome.NEEDS_REVIEW) {
                // There is money at the gateway but no transaction row here to post it against. The
                // settlement service has already made the row terminal, so the next pass will not select
                // it; this is a repair for a person, not a retry for the job.
                log.error("UNPOSTED MONEY: payment {} for registration {} has no transaction row; "
                                + "flagged NEEDS_REVIEW", authorization.getProviderOrderCode(),
                        authorization.getRegistrationId());
            } else {
                // The amount the gateway paid is not the amount this platform asked for. The row has been
                // marked AMOUNT_MISMATCH by the settlement service, so it will not be asked about again;
                // the money still needs a person.
                log.error("UNPOSTED MONEY: payment {} for registration {} paid {} but authorised {}",
                        authorization.getProviderOrderCode(), authorization.getRegistrationId(),
                        snapshot.amountPaid(), authorization.getAmount());
            }
            return;
        }
        // The link is dead without being paid. Recording the gateway's verdict ends the scanning of this row
        // and leaves the reason where a person looking at the order will find it.
        authorizations.markStatus(authorization.getRegistrationId(), snapshot.state());
        log.info("Payment {} for registration {} ended {}; no money was taken",
                authorization.getProviderOrderCode(), authorization.getRegistrationId(), snapshot.state());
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
}
