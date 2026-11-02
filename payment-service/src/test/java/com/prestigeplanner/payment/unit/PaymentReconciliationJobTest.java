package com.prestigeplanner.payment.unit;

import com.prestigeplanner.payment.entity.PaymentAuthorization;
import com.prestigeplanner.payment.provider.PaymentProvider;
import com.prestigeplanner.payment.provider.PaymentProviderService;
import com.prestigeplanner.payment.provider.PaymentProvider.Snapshot;
import com.prestigeplanner.payment.provider.WebhookVerification;
import com.prestigeplanner.payment.repository.PaymentAuthorizationRepository;
import com.prestigeplanner.payment.service.PaymentReconciliationJob;
import com.prestigeplanner.payment.service.PaymentWebhookService;
import com.prestigeplanner.payment.service.PaymentWebhookService.Outcome;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * The webhook has no retry on this side, so this job is what stands between "the payer's money left their
 * bank" and "nothing here ever recorded it". Each test is one of the things the gateway can say.
 */
class PaymentReconciliationJobTest {
    private final PaymentAuthorizationRepository authorizations = mock(PaymentAuthorizationRepository.class);
    private final PaymentProviderService providers = mock(PaymentProviderService.class);
    private final PaymentWebhookService webhooks = mock(PaymentWebhookService.class);
    private final PaymentReconciliationJob job =
            new PaymentReconciliationJob(authorizations, providers, webhooks, 5, 50, 5, 60, 1440);

    @Test
    void settlesAPaymentTheWebhookNeverDeliveredUnderTheGatewaysOwnReference() {
        PaymentAuthorization pending = pendingAuthorization();
        when(authorizations.findUnsettledPending(any(), anyInt())).thenReturn(List.of(pending));
        when(providers.require("PAYOS")).thenReturn(gatewayReturning(new Snapshot(
                Snapshot.PAID, new BigDecimal("5000"), "FT24000000001")));
        when(webhooks.settleFromGateway("PAYOS", "FT24000000001", "123456", new BigDecimal("5000")))
                .thenReturn(Outcome.ACCEPTED);

        job.reconcileUnsettledPayments();

        // The transfer reference, not a locally invented id: a webhook for the same money that arrives later
        // has to land on this receipt row instead of posting a second entry.
        verify(webhooks).settleFromGateway("PAYOS", "FT24000000001", "123456", new BigDecimal("5000"));
    }

    @Test
    void leavesALiveLinkAlone() {
        PaymentAuthorization pending = pendingAuthorization();
        when(authorizations.findUnsettledPending(any(), anyInt())).thenReturn(List.of(pending));
        when(providers.require("PAYOS")).thenReturn(gatewayReturning(
                new Snapshot(Snapshot.PENDING, null, null)));

        job.reconcileUnsettledPayments();

        verifyNoInteractions(webhooks);
        verify(authorizations, never()).markStatus(any(), any());
    }

    @Test
    void closesACommittedIntentTheGatewayNeverCreated() {
        PaymentAuthorization pending = pendingAuthorization();
        when(authorizations.findUnsettledPending(any(), anyInt())).thenReturn(List.of(pending));
        when(providers.require("PAYOS")).thenReturn(new StubGateway());

        job.reconcileUnsettledPayments();

        // The intent was committed before the create call. A definitive "no such link" after the grace
        // period is a failed create, not a payment that should be scanned forever.
        verify(authorizations).markStatusIfPending(pending.getRegistrationId(), "FAILED");
        verifyNoInteractions(webhooks);
    }

    @Test
    void closesADeadLinkWithoutTouchingTheLedger() {
        PaymentAuthorization pending = pendingAuthorization();
        when(authorizations.findUnsettledPending(any(), anyInt())).thenReturn(List.of(pending));
        when(providers.require("PAYOS")).thenReturn(gatewayReturning(
                new Snapshot(Snapshot.EXPIRED, null, null)));

        job.reconcileUnsettledPayments();

        verify(authorizations).markStatus(pending.getRegistrationId(), Snapshot.EXPIRED);
        verifyNoInteractions(webhooks);
    }

    /**
     * A mismatch is terminal. The settlement service marks the row, so the next pass no longer selects it;
     * the job only reports it loudly because the money still needs a person.
     */
    @Test
    void aMismatchedAmountIsNotRetriedAsIfItWereStillUnpaid() {
        PaymentAuthorization pending = pendingAuthorization();
        when(authorizations.findUnsettledPending(any(), anyInt())).thenReturn(List.of(pending));
        when(providers.require("PAYOS")).thenReturn(gatewayReturning(
                new Snapshot(Snapshot.PAID, new BigDecimal("1.00"), "FT24000000001")));
        when(webhooks.settleFromGateway("PAYOS", "FT24000000001", "123456", new BigDecimal("1.00")))
                .thenReturn(Outcome.AMOUNT_MISMATCH);

        assertThatCode(job::reconcileUnsettledPayments).doesNotThrowAnyException();

        verify(webhooks).settleFromGateway("PAYOS", "FT24000000001", "123456", new BigDecimal("1.00"));
    }

    /**
     * An orphaned authorisation is terminal once the settlement service flags it. The job must accept that
     * answer without throwing, so the row leaves the PENDING queue instead of being retried forever.
     */
    @Test
    void anAuthorizationWithoutATransactionIsFlaggedAndNotRetried() {
        PaymentAuthorization pending = pendingAuthorization();
        when(authorizations.findUnsettledPending(any(), anyInt())).thenReturn(List.of(pending));
        when(providers.require("PAYOS")).thenReturn(gatewayReturning(
                new Snapshot(Snapshot.PAID, new BigDecimal("5000"), "FT24000000001")));
        when(webhooks.settleFromGateway("PAYOS", "FT24000000001", "123456", new BigDecimal("5000")))
                .thenReturn(Outcome.NEEDS_REVIEW);

        assertThatCode(job::reconcileUnsettledPayments).doesNotThrowAnyException();

        verify(webhooks).settleFromGateway("PAYOS", "FT24000000001", "123456", new BigDecimal("5000"));
    }

    /**
     * A payment that is already in the ledger is not posted twice; the settlement service repairs a row
     * that an earlier, non-settling delivery left PENDING.
     */
    @Test
    void anAlreadySettledPaymentAddsNothing() {
        PaymentAuthorization pending = pendingAuthorization();
        when(authorizations.findUnsettledPending(any(), anyInt())).thenReturn(List.of(pending));
        when(providers.require("PAYOS")).thenReturn(gatewayReturning(
                new Snapshot(Snapshot.PAID, new BigDecimal("5000"), "FT24000000001")));
        when(webhooks.settleFromGateway("PAYOS", "FT24000000001", "123456", new BigDecimal("5000")))
                .thenReturn(Outcome.ALREADY_SETTLED);

        assertThatCode(job::reconcileUnsettledPayments).doesNotThrowAnyException();

        verify(webhooks).settleFromGateway("PAYOS", "FT24000000001", "123456", new BigDecimal("5000"));
    }

    /**
     * A gateway that cannot be reached answers nothing at all, and "I could not ask" must never be written
     * down as "this payment did not happen": the row stays PENDING and the next pass asks again.
     */
    @Test
    void anUnreachableGatewayLeavesTheRowPendingForTheNextPass() {
        PaymentAuthorization pending = pendingAuthorization();
        when(authorizations.findUnsettledPending(any(), anyInt())).thenReturn(List.of(pending));
        PaymentProvider unreachable = gatewayFailingWith(new IllegalStateException("PayOS timed out"));
        when(providers.require("PAYOS")).thenReturn(unreachable);

        assertThatCode(job::reconcileUnsettledPayments).doesNotThrowAnyException();

        verify(authorizations, never()).markStatus(any(), any());
        verifyNoInteractions(webhooks);
    }

    /** Only payments older than the grace period are worth an HTTP call; the rest are still being paid. */
    @Test
    void asksOnlyForRowsOlderThanItsGracePeriod() {
        when(authorizations.findUnsettledPending(any(), anyInt())).thenReturn(List.of());

        job.reconcileUnsettledPayments();

        verify(authorizations).findUnsettledPending(
                org.mockito.ArgumentMatchers.argThat(cutoff -> cutoff.isBefore(Instant.now().minusSeconds(60 * 4))),
                eq(50));
    }

    /**
     * The lost race: the registration and the link are already CANCELLED, yet the payer's transfer
     * reached PayOS and the webhook never arrived. The job has to look at the terminal row, settle the
     * money, and leave order-service to turn payment.succeeded into a refund work item.
     */
    @Test
    void settlesAPaidTerminalRowThatTheOldQueryNeverSaw() {
        PaymentAuthorization cancelled = terminalAuthorization("CANCELLED");
        when(authorizations.findTerminalDueForRecheck(any(), any(), anyInt())).thenReturn(List.of(cancelled));
        when(providers.require("PAYOS")).thenReturn(gatewayReturning(new Snapshot(
                Snapshot.PAID, new BigDecimal("5000"), "FT24000000001")));
        when(webhooks.settleFromGateway("PAYOS", "FT24000000001", "123456", new BigDecimal("5000")))
                .thenReturn(Outcome.ACCEPTED);

        job.reconcileUnsettledPayments();

        verify(webhooks).settleFromGateway("PAYOS", "FT24000000001", "123456", new BigDecimal("5000"));
        verify(authorizations).markTerminalReconciled(cancelled.getRegistrationId());
    }

    /** A terminal row the gateway still says is unpaid is a definitive no-money answer. */
    @Test
    void marksATerminalRowUnpaidOnceTheGatewayAgrees() {
        PaymentAuthorization cancelled = terminalAuthorization("CANCELLED");
        when(authorizations.findTerminalDueForRecheck(any(), any(), anyInt())).thenReturn(List.of(cancelled));
        when(providers.require("PAYOS")).thenReturn(gatewayReturning(
                new Snapshot(Snapshot.CANCELLED, null, null)));

        job.reconcileUnsettledPayments();

        verify(authorizations).markTerminalReconciled(cancelled.getRegistrationId());
        verifyNoInteractions(webhooks);
    }

    /**
     * "I could not ask" is not "there is no money". The terminal row stays unresolved and gets a
     * durable next-check time.
     */
    @Test
    void anUnreachableGatewayReschedulesATerminalRowInsteadOfClosingIt() {
        PaymentAuthorization cancelled = terminalAuthorization("CANCELLED");
        when(authorizations.findTerminalDueForRecheck(any(), any(), anyInt())).thenReturn(List.of(cancelled));
        when(providers.require("PAYOS")).thenReturn(gatewayFailingWith(
                new IllegalStateException("PayOS timed out")));

        job.reconcileUnsettledPayments();

        verify(authorizations).rescheduleTerminalReconciliation(eq(cancelled.getRegistrationId()), any());
        verify(authorizations, never()).markTerminalReconciled(any());
    }

    /**
     * Money arrived, but not the amount this platform authorised. The ledger must not move; a person
     * still has to send it back, so the job emits the refund signal rather than only logging.
     */
    @Test
    void aTerminalMismatchPublishesARefundWorkItem() {
        PaymentAuthorization cancelled = terminalAuthorization("CANCELLED");
        when(authorizations.findTerminalDueForRecheck(any(), any(), anyInt())).thenReturn(List.of(cancelled));
        when(providers.require("PAYOS")).thenReturn(gatewayReturning(new Snapshot(
                Snapshot.PAID, new BigDecimal("1.00"), "FT24000000001")));
        when(webhooks.settleFromGateway("PAYOS", "FT24000000001", "123456", new BigDecimal("1.00")))
                .thenReturn(Outcome.AMOUNT_MISMATCH);

        job.reconcileUnsettledPayments();

        verify(authorizations).markStatusIfNotSucceeded(cancelled.getRegistrationId(), "AMOUNT_MISMATCH");
        verify(webhooks).publishRefundRequired(eq(cancelled.getRegistrationId()), eq("PAYOS"),
                eq("FT24000000001"), eq("123456"), eq(new BigDecimal("1.00")),
                eq("Payment received after cancellation with an amount mismatch"));
        verify(authorizations).markTerminalReconciled(cancelled.getRegistrationId());
    }

    /**
     * The ledger already held the money (for example the webhook settled it but its event was lost).
     * The order was cancelled, so the refund work item is still required.
     */
    @Test
    void anAlreadySettledTerminalRowStillPublishesARefundWorkItem() {
        PaymentAuthorization cancelled = terminalAuthorization("CANCELLED");
        when(authorizations.findTerminalDueForRecheck(any(), any(), anyInt())).thenReturn(List.of(cancelled));
        when(providers.require("PAYOS")).thenReturn(gatewayReturning(new Snapshot(
                Snapshot.PAID, new BigDecimal("5000"), "FT24000000001")));
        when(webhooks.settleFromGateway("PAYOS", "FT24000000001", "123456", new BigDecimal("5000")))
                .thenReturn(Outcome.ALREADY_SETTLED);

        job.reconcileUnsettledPayments();

        verify(webhooks).publishRefundRequired(eq(cancelled.getRegistrationId()), eq("PAYOS"),
                eq("FT24000000001"), eq("123456"), eq(new BigDecimal("5000")),
                eq("Payment already settled after the registration was cancelled"));
        verify(authorizations).markTerminalReconciled(cancelled.getRegistrationId());
    }

    /**
     * A locally-cancelled link that PayOS still thinks is live is a dangerous inconsistency: close it
     * again and keep the row unresolved instead of pretending the cancellation stuck.
     */
    @Test
    void aStillLiveTerminalLinkIsClosedAgainAndRescheduled() {
        PaymentAuthorization cancelled = terminalAuthorization("CANCELLED");
        PaymentProvider gateway = mock(PaymentProvider.class);
        when(gateway.inspect("123456")).thenReturn(Optional.of(new Snapshot(Snapshot.PENDING, null, null)));
        when(authorizations.findTerminalDueForRecheck(any(), any(), anyInt())).thenReturn(List.of(cancelled));
        when(providers.require("PAYOS")).thenReturn(gateway);

        job.reconcileUnsettledPayments();

        verify(gateway).cancel("123456", "Registration cancelled");
        verify(authorizations).rescheduleTerminalReconciliation(eq(cancelled.getRegistrationId()), any());
        verify(authorizations, never()).markTerminalReconciled(any());
    }

    @Test
    void theDailyAuditRechecksATerminalRowEvenWhenItWasAlreadyMarked() {
        PaymentAuthorization cancelled = terminalAuthorization("CANCELLED");
        cancelled.setReconciledAt(Instant.now());
        when(providers.require("PAYOS")).thenReturn(gatewayReturning(new Snapshot(
                Snapshot.PAID, new BigDecimal("5000"), "FT24000000001")));
        when(webhooks.settleFromGateway("PAYOS", "FT24000000001", "123456", new BigDecimal("5000")))
                .thenReturn(Outcome.ACCEPTED);

        PaymentReconciliationJob.Result result = job.reconcileForAudit(cancelled);

        assertThat(result).isEqualTo(PaymentReconciliationJob.Result.SETTLED);
        verify(webhooks).settleFromGateway("PAYOS", "FT24000000001", "123456", new BigDecimal("5000"));
    }

    private static PaymentAuthorization pendingAuthorization() {
        return PaymentAuthorization.builder()
                .id(UUID.randomUUID())
                .registrationId(UUID.randomUUID())
                .provider("PAYOS")
                .status("PENDING")
                .providerOrderCode("123456")
                .paymentUrl("https://pay.payos.vn/web/link-1")
                .amount(new BigDecimal("5000"))
                .build();
    }

    private static PaymentAuthorization terminalAuthorization(String status) {
        return PaymentAuthorization.builder()
                .id(UUID.randomUUID())
                .registrationId(UUID.randomUUID())
                .provider("PAYOS")
                .status(status)
                .providerOrderCode("123456")
                .paymentUrl("https://pay.payos.vn/web/link-1")
                .amount(new BigDecimal("5000"))
                .reconciliationAttempts(0)
                .build();
    }

    private static PaymentProvider gatewayReturning(Snapshot snapshot) {
        return new StubGateway() {
            @Override
            public Optional<Snapshot> inspect(String providerOrderCode) {
                return Optional.of(snapshot);
            }
        };
    }

    private static PaymentProvider gatewayFailingWith(RuntimeException failure) {
        return new StubGateway() {
            @Override
            public Optional<Snapshot> inspect(String providerOrderCode) {
                throw failure;
            }
        };
    }

    private static class StubGateway implements PaymentProvider {
        @Override
        public com.prestigeplanner.payment.provider.PaymentAuthorization authorize(UUID registrationId, UUID userId,
                                                                                   UUID eventId, UUID organizerId,
                                                                                   BigDecimal amount, String description) {
            throw new UnsupportedOperationException("not used by the reconciliation job");
        }

        @Override
        public WebhookVerification verifyWebhook(String rawBody, Map<String, String> headers) {
            throw new UnsupportedOperationException("not used by the reconciliation job");
        }

        @Override
        public Optional<Snapshot> inspect(String providerOrderCode) {
            return Optional.empty();
        }

        @Override
        public String providerName() {
            return "PAYOS";
        }
    }
}
