package com.prestigeplanner.payment.unit;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.payment.client.UserDirectoryClient;
import com.prestigeplanner.payment.dto.response.WithdrawalResponse;
import com.prestigeplanner.payment.entity.LedgerAccount;
import com.prestigeplanner.payment.provider.PaymentProviderService;
import com.prestigeplanner.payment.repository.OrganizerFinanceBalanceRepository;
import com.prestigeplanner.payment.repository.PaymentAuthorizationRepository;
import com.prestigeplanner.payment.repository.PaymentOutboxRepository;
import com.prestigeplanner.payment.repository.PaymentSettingsRepository;
import com.prestigeplanner.payment.repository.PaymentTransactionRepository;
import com.prestigeplanner.payment.repository.WithdrawalRepository;
import com.prestigeplanner.payment.service.EscrowService;
import com.prestigeplanner.payment.service.JournalService;
import com.prestigeplanner.payment.service.JournalService.Posting;
import com.prestigeplanner.payment.service.PaymentFinanceService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class WithdrawalProcessedOutboxTest {
    private final PaymentAuthorizationRepository authorizations = mock(PaymentAuthorizationRepository.class);
    private final PaymentTransactionRepository transactions = mock(PaymentTransactionRepository.class);
    private final WithdrawalRepository withdrawals = mock(WithdrawalRepository.class);
    private final OrganizerFinanceBalanceRepository balances = mock(OrganizerFinanceBalanceRepository.class);
    private final JournalService journal = mock(JournalService.class);
    private final PaymentSettingsRepository settings = mock(PaymentSettingsRepository.class);
    private final PaymentProviderService providers = mock(PaymentProviderService.class);
    private final PaymentOutboxRepository outbox = mock(PaymentOutboxRepository.class);
    private final UserDirectoryClient users = mock(UserDirectoryClient.class);
    private final EscrowService escrow = mock(EscrowService.class);
    private final PlatformTransactionManager transactionManager = mock(PlatformTransactionManager.class);
    private final PaymentFinanceService service = new PaymentFinanceService(
            authorizations, transactions, withdrawals, balances, journal, settings, providers,
            outbox, users, new TransactionTemplate(transactionManager), new ObjectMapper(), escrow);

    @BeforeEach
    void runTheTransactionalSeamInline() {
        when(transactionManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
    }

    @Test
    void completedWithdrawalWritesImmutableNotificationEvent() {
        UUID withdrawalId = UUID.randomUUID();
        UUID organizerId = UUID.randomUUID();
        UUID processorId = UUID.randomUUID();
        var snapshot = new WithdrawalRepository.WithdrawalSnapshot(
                withdrawalId, organizerId, new BigDecimal("125000.00"),
                "Bank", "123456", "Organizer", "PENDING");
        when(withdrawals.findSnapshotById(withdrawalId)).thenReturn(Optional.of(snapshot));
        when(withdrawals.hasProof(withdrawalId)).thenReturn(true);
        when(withdrawals.startProcessing(withdrawalId, processorId, "Transferred")).thenReturn(true);
        when(withdrawals.complete(eq(withdrawalId), eq(processorId), eq("Transferred"), eq("FT-2026-0001"),
                any(Instant.class))).thenReturn(true);
        when(withdrawals.findResponseById(withdrawalId)).thenReturn(Optional.of(
                WithdrawalResponse.builder().id(withdrawalId).status("COMPLETED").build()));
        when(users.email(organizerId)).thenReturn("organizer@example.test");

        service.processWithdrawal(withdrawalId, processorId, "completed", "Transferred", "FT-2026-0001");

        verify(withdrawals).startProcessing(withdrawalId, processorId, "Transferred");
        verify(withdrawals).complete(eq(withdrawalId), eq(processorId), eq("Transferred"),
                eq("FT-2026-0001"), any(Instant.class));

        verify(outbox).append(any(UUID.class), eq("withdrawal.processed"), eq(withdrawalId),
                argThat(payload -> payload.contains("organizer@example.test")
                        && payload.contains("125000.00")
                        && payload.contains("COMPLETED")
                        && payload.contains("Transferred")));
        verify(balances, never()).restoreAvailable(any(), any());
        // Settling moves the money out of clearing and out of the provider account for good: nothing
        // here may put it back into what the organizer can withdraw.
        verify(journal).post(eq("WITHDRAWAL_PAID"), eq("WITHDRAWAL"), eq(withdrawalId), any(), any(),
                argThat(lines -> moves(lines, LedgerAccount.PAYOUT_CLEARING, LedgerAccount.CASH_AT_PROVIDER,
                        new BigDecimal("125000.00"))));
    }

    @Test
    void rejectedWithdrawalRestoresAvailableBalanceAndWritesEvent() {
        UUID withdrawalId = UUID.randomUUID();
        UUID organizerId = UUID.randomUUID();
        UUID processorId = UUID.randomUUID();
        BigDecimal amount = new BigDecimal("50000.00");
        when(withdrawals.findSnapshotById(withdrawalId)).thenReturn(Optional.of(
                new WithdrawalRepository.WithdrawalSnapshot(
                        withdrawalId, organizerId, amount, "Bank", "123", "Owner", "PENDING")));
        when(withdrawals.reject(withdrawalId, processorId, "Invalid account")).thenReturn(true);
        when(withdrawals.findResponseById(withdrawalId)).thenReturn(Optional.of(
                WithdrawalResponse.builder().id(withdrawalId).status("REJECTED").build()));
        when(users.email(organizerId)).thenReturn("organizer@example.test");

        service.processWithdrawal(withdrawalId, processorId, "REJECTED", "Invalid account");

        verify(balances).restoreAvailable(organizerId, amount);
        verify(journal).post(eq("WITHDRAWAL_REJECTED"), eq("WITHDRAWAL"), eq(withdrawalId), any(), any(),
                argThat(lines -> moves(lines, LedgerAccount.PAYOUT_CLEARING, LedgerAccount.ORGANIZER_PAYABLE, amount)));
        verify(outbox).append(any(UUID.class), eq("withdrawal.processed"), eq(withdrawalId), any());
    }

    @Test
    void startingTheTransferMovesNoMoneyAndEmitsNoEvent() {
        UUID withdrawalId = UUID.randomUUID();
        UUID organizerId = UUID.randomUUID();
        UUID processorId = UUID.randomUUID();
        when(withdrawals.findSnapshotById(withdrawalId)).thenReturn(Optional.of(
                new WithdrawalRepository.WithdrawalSnapshot(
                        withdrawalId, organizerId, new BigDecimal("70000.00"), "Bank", "123", "Owner", "PENDING")));
        when(withdrawals.startProcessing(withdrawalId, processorId, "Picked up")).thenReturn(true);
        when(withdrawals.findResponseById(withdrawalId)).thenReturn(Optional.of(
                WithdrawalResponse.builder().id(withdrawalId).status("PROCESSING").build()));

        assertThat(service.processWithdrawal(withdrawalId, processorId, "PROCESSING", "Picked up").getStatus())
                .isEqualTo("PROCESSING");

        verify(withdrawals).startProcessing(withdrawalId, processorId, "Picked up");
        // No money has left the platform yet: the ledger must not move and no downstream service may be told
        // the withdrawal was processed, or the organizer would be emailed a payout that has not happened.
        verify(journal, never()).post(any(), any(), any(), any(), any(), any());
        verify(balances, never()).restoreAvailable(any(), any());
        verify(outbox, never()).append(any(), any(), any(), any());
        verifyNoUserLookup();
    }

    @Test
    void alreadyProcessedWithdrawalDoesNotCreateAnotherEvent() {        UUID withdrawalId = UUID.randomUUID();
        when(withdrawals.findSnapshotById(withdrawalId)).thenReturn(Optional.of(
                new WithdrawalRepository.WithdrawalSnapshot(
                        withdrawalId, UUID.randomUUID(), BigDecimal.ONE,
                        "Bank", "123", "Owner", "COMPLETED")));

        assertThatThrownBy(() -> service.processWithdrawal(
                withdrawalId, UUID.randomUUID(), "COMPLETED", "again", "FT-2026-0001"))
                .isInstanceOfSatisfying(ResponseStatusException.class, error -> {
                    assertThat(error.getStatusCode().value()).isEqualTo(409);
                    assertThat(error.getReason()).contains("already processed");
                });
        verifyNoEventWritten();
    }

    private void verifyNoEventWritten() {
        verify(outbox, never()).append(any(), any(), any(), any());
        verifyNoUserLookup();
    }

    /** Exactly two lines: {@code amount} debited on one account and credited on the other. */
    private static boolean moves(List<Posting> lines, LedgerAccount debitAccount, LedgerAccount creditAccount,
                                 BigDecimal amount) {
        return lines.size() == 2
                && lines.get(0).account() == debitAccount
                && lines.get(0).debit().compareTo(amount) == 0
                && lines.get(0).credit().compareTo(BigDecimal.ZERO) == 0
                && lines.get(1).account() == creditAccount
                && lines.get(1).credit().compareTo(amount) == 0
                && lines.get(1).debit().compareTo(BigDecimal.ZERO) == 0;
    }

    private void verifyNoUserLookup() {
        verify(users, never()).email(any());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"REJECTED", "COMPLETED"})
    void vendorWithdrawalUsesSameGuardedAdminProcess(String status) {
        var vendorBalances = mock(com.prestigeplanner.payment.repository.VendorFinanceBalanceRepository.class);
        var vendorService = new PaymentFinanceService(authorizations, transactions, withdrawals, balances,
                journal, settings, providers, outbox, users, new TransactionTemplate(transactionManager),
                new ObjectMapper(), escrow, mock(com.prestigeplanner.payment.service.PaymentLinkTransactions.class),
                mock(com.prestigeplanner.payment.repository.BookingSettlementRepository.class), vendorBalances);
        UUID id = UUID.randomUUID(), vendor = UUID.randomUUID(), admin = UUID.randomUUID();
        BigDecimal amount = new BigDecimal("1000");
        when(withdrawals.findSnapshotById(id)).thenReturn(Optional.of(new WithdrawalRepository.WithdrawalSnapshot(
                id, vendor, amount, "Bank", "123", "Vendor", "PROCESSING", "VENDOR")));
        when(users.email(vendor)).thenReturn("vendor@example.test");
        when(withdrawals.findResponseById(id)).thenReturn(Optional.of(WithdrawalResponse.builder()
                .id(id).payeeType("VENDOR").payeeId(vendor).status(status).build()));
        when(withdrawals.reject(id, admin, "note")).thenReturn(true);
        when(vendorBalances.restoreAvailable(vendor, amount)).thenReturn(1);
        when(withdrawals.hasProof(id)).thenReturn(true);
        when(withdrawals.complete(eq(id), eq(admin), eq("note"), eq("REF"), any())).thenReturn(true);
        assertThat(vendorService.processWithdrawal(id, admin, status, "note", "REF").getPayeeType()).isEqualTo("VENDOR");
        if ("REJECTED".equals(status)) {
            verify(vendorBalances).restoreAvailable(vendor, amount);
            verify(journal).post(eq("WITHDRAWAL_REJECTED"), eq("WITHDRAWAL"), eq(id), any(), any(),
                    argThat(p -> moves(p, LedgerAccount.PAYOUT_CLEARING, LedgerAccount.VENDOR_PAYABLE, amount)));
        } else {
            verifyNoVendorRestore(vendorBalances);
            verify(journal).post(eq("WITHDRAWAL_PAID"), eq("WITHDRAWAL"), eq(id), any(), any(),
                    argThat(p -> moves(p, LedgerAccount.PAYOUT_CLEARING, LedgerAccount.CASH_AT_PROVIDER, amount)));
        }
        verify(balances, never()).restoreAvailable(any(), any());
        when(withdrawals.reject(id, admin, "note")).thenReturn(false);
        when(withdrawals.complete(eq(id), eq(admin), eq("note"), eq("REF"), any())).thenReturn(false);
        assertThatThrownBy(() -> vendorService.processWithdrawal(id, admin, status, "note", "REF"))
                .isInstanceOf(ResponseStatusException.class);
    }

    private void verifyNoVendorRestore(com.prestigeplanner.payment.repository.VendorFinanceBalanceRepository repository) {
        verify(repository, never()).restoreAvailable(any(), any());
    }
}
