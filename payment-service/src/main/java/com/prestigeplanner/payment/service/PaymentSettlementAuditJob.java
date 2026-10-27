package com.prestigeplanner.payment.service;

import com.prestigeplanner.payment.entity.PaymentAuthorization;
import com.prestigeplanner.payment.provider.PaymentProvider;
import com.prestigeplanner.payment.repository.PaymentAuthorizationRepository;
import com.prestigeplanner.payment.service.PaymentReconciliationJob.Result;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

/**
 * The independent daily settlement audit.
 *
 * <p>The per-minute reconciliation job can be stopped by a deployment, a database outage, or a bug in
 * its retry cadence. This pass asks the gateway about every recent authorisation that is not already
 * settled, regardless of whether the normal queue thinks it is due. It is intentionally redundant: the
 * normal pass is the fast path, this is the "did we miss anything?" pass.
 *
 * <p>PayOS's Java SDK exposes payment links, not a bulk settlement-report endpoint. The audit therefore
 * walks the same gateway truth through {@link PaymentProvider#inspect}. The query is bounded by a recent
 * lookback window and a batch size; if a real settlement report becomes available, this is the seam
 * where it belongs.
 */
@Component
@ConditionalOnProperty(name = "prestigeplanner.payment.persistence-enabled", havingValue = "true")
public class PaymentSettlementAuditJob {
    private static final Logger log = LoggerFactory.getLogger(PaymentSettlementAuditJob.class);

    private final PaymentAuthorizationRepository authorizations;
    private final PaymentReconciliationJob reconciliation;
    private final int lookbackDays;
    private final int batchSize;

    public PaymentSettlementAuditJob(
            PaymentAuthorizationRepository authorizations,
            PaymentReconciliationJob reconciliation,
            @Value("${prestigeplanner.payment.settlement-audit-lookback-days:30}") int lookbackDays,
            @Value("${prestigeplanner.payment.settlement-audit-batch-size:200}") int batchSize) {
        this.authorizations = authorizations;
        this.reconciliation = reconciliation;
        this.lookbackDays = Math.max(1, lookbackDays);
        this.batchSize = Math.max(1, batchSize);
    }

    @Scheduled(cron = "${prestigeplanner.payment.settlement-audit-cron:0 15 2 * * *}")
    public void auditRecentSettlements() {
        Instant since = Instant.now().minus(lookbackDays, ChronoUnit.DAYS);
        UUID afterId = new UUID(0L, 0L);
        int checked = 0, settled = 0, refunds = 0, noPayment = 0, stillLive = 0, unposted = 0, unreachable = 0,
                unknown = 0;

        while (true) {
            List<PaymentAuthorization> page =
                    authorizations.findRecentUnsettledForAudit(since, afterId, batchSize);
            if (page.isEmpty()) break;
            for (PaymentAuthorization authorization : page) {
                Result result = reconciliation.reconcileForAudit(authorization);
                switch (result) {
                    case SETTLED, ALREADY_SETTLED -> settled++;
                    case REFUND_REQUIRED -> refunds++;
                    case NO_PAYMENT -> noPayment++;
                    case STILL_LIVE -> stillLive++;
                    case UNPOSTED -> unposted++;
                    case UNREACHABLE -> unreachable++;
                    case UNKNOWN -> unknown++;
                }
            }
            checked += page.size();
            afterId = page.get(page.size() - 1).getId();
            if (page.size() < batchSize) break;
        }

        log.info("Settlement audit: checked={} settled={} refundRequired={} noPayment={} stillLive={} "
                        + "unposted={} unreachable={} unknown={} lookbackDays={}",
                checked, settled, refunds, noPayment, stillLive, unposted, unreachable, unknown,
                lookbackDays);
    }
}
