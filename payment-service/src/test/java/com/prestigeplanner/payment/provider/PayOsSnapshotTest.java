package com.prestigeplanner.payment.provider;

import com.prestigeplanner.payment.provider.PaymentProvider.Snapshot;
import org.junit.jupiter.api.Test;
import vn.payos.model.v2.paymentRequests.PaymentLink;
import vn.payos.model.v2.paymentRequests.PaymentLinkStatus;
import vn.payos.model.v2.paymentRequests.Transaction;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * How PayOS's eight statuses fold into the five the service reasons about, and where the settlement
 * reference comes from. Pure mapping, so it runs without a sandbox — reaching PayOS itself is what the
 * local E2E in {@code docs/payment-payos-local-e2e.md} is for.
 */
class PayOsSnapshotTest {

    @Test
    void aReplacementMovesTheOrderCodeForwardWithoutReusingTheDeadOne() {
        UUID registrationId = UUID.randomUUID();
        long first = PayOsPaymentStrategy.orderCodeFor(registrationId);
        long replacement = PayOsPaymentStrategy.replacementOrderCode(registrationId, String.valueOf(first));

        assertThat(replacement).isNotEqualTo(first);
        // A retry of the retry has to move again; deriving from the abandoned code is what makes it stable
        // for the same dead link without ever returning to a code PayOS still holds.
        assertThat(PayOsPaymentStrategy.replacementOrderCode(registrationId, String.valueOf(replacement)))
                .isNotEqualTo(replacement);
    }

    @Test
    void aPaidLinkCarriesTheTransferReferenceAndWhatWasActuallyPaid() {
        Snapshot snapshot = PayOsPaymentStrategy.snapshot(link(PaymentLinkStatus.PAID, 5000L, 5000L,
                List.of(transaction("FT24000000001", 5000L))));

        assertThat(snapshot.state()).isEqualTo(Snapshot.PAID);
        assertThat(snapshot.amountPaid()).isEqualByComparingTo(new BigDecimal("5000"));
        // The same value PayOS puts in its webhook: that is what lets the two paths collapse into one receipt.
        assertThat(snapshot.settlementReference()).isEqualTo("FT24000000001");
    }

    @Test
    void anExpiredLinkIsTerminalRatherThanPending() {
        assertThat(PayOsPaymentStrategy.snapshot(link(PaymentLinkStatus.EXPIRED, 0L, 5000L, List.of())).state())
                .isEqualTo(Snapshot.EXPIRED);
    }

    /** Underpaid is not a dead link and not a settlement: the payer can still transfer the rest. */
    @Test
    void aPartialPaymentStaysPending() {
        assertThat(PayOsPaymentStrategy.snapshot(link(PaymentLinkStatus.UNDERPAID, 1000L, 5000L, List.of())).state())
                .isEqualTo(Snapshot.PENDING);
    }

    /** A paid link with no transfer listed still names the amount that was taken, just no reference. */
    @Test
    void aPaidLinkWithNoTransferListedStillReportsWhatWasPaid() {
        Snapshot snapshot = PayOsPaymentStrategy.snapshot(link(PaymentLinkStatus.PAID, 5000L, 5000L, List.of()));

        assertThat(snapshot.amountPaid()).isEqualByComparingTo(new BigDecimal("5000"));
        assertThat(snapshot.settlementReference()).isNull();
    }

    @Test
    void aCancelledLinkIsTerminal() {
        assertThat(PayOsPaymentStrategy.snapshot(link(PaymentLinkStatus.CANCELLED, 0L, 5000L, List.of())).state())
                .isEqualTo(Snapshot.CANCELLED);
    }

    private static PaymentLink link(PaymentLinkStatus status, Long amountPaid, Long amount,
                                    List<Transaction> transactions) {
        return PaymentLink.builder()
                .id("link-1")
                .orderCode(123456L)
                .amount(amount)
                .amountPaid(amountPaid)
                .amountRemaining(amount - amountPaid)
                .status(status)
                .createdAt("2026-10-25 10:00:00")
                .transactions(transactions)
                .build();
    }

    private static Transaction transaction(String reference, Long amount) {
        return Transaction.builder()
                .reference(reference)
                .amount(amount)
                .accountNumber("12345678")
                .description("Ticket 123456")
                .transactionDateTime("2026-10-25 10:00:00")
                .build();
    }
}
