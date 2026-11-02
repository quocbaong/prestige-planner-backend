package com.prestigeplanner.payment.unit;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.payment.client.UserDirectoryClient;
import com.prestigeplanner.payment.dto.response.PaymentCancellationResponse;
import com.prestigeplanner.payment.entity.PaymentAuthorization;
import com.prestigeplanner.payment.provider.PaymentProvider;
import com.prestigeplanner.payment.provider.PaymentProvider.Snapshot;
import com.prestigeplanner.payment.provider.PaymentProviderService;
import com.prestigeplanner.payment.repository.OrganizerFinanceBalanceRepository;
import com.prestigeplanner.payment.repository.PaymentAuthorizationRepository;
import com.prestigeplanner.payment.repository.PaymentOutboxRepository;
import com.prestigeplanner.payment.repository.PaymentSettingsRepository;
import com.prestigeplanner.payment.repository.PaymentTransactionRepository;
import com.prestigeplanner.payment.repository.WithdrawalRepository;
import com.prestigeplanner.payment.service.EscrowService;
import com.prestigeplanner.payment.service.JournalService;
import com.prestigeplanner.payment.service.PaymentFinanceService;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Closing a link is the only thing that stops a cancelled order from being paid. It must be safe to
 * repeat, must not overwrite a payment that already arrived, and must leave a link pending when the
 * gateway could not be asked.
 */
class PaymentCancellationTest {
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

    @Test
    void aPendingLinkIsCancelledAtTheGatewayAndLocally() {
        UUID registrationId = UUID.randomUUID();
        PaymentProvider gateway = mock(PaymentProvider.class);
        when(authorizations.findByRegistrationIdForUpdate(registrationId))
                .thenReturn(Optional.of(row(registrationId, "PENDING", "123")));
        when(providers.require("PAYOS")).thenReturn(gateway);
        when(gateway.inspect("123")).thenReturn(Optional.of(new Snapshot(Snapshot.PENDING, null, null)));

        PaymentCancellationResponse response = service.cancel(registrationId, "Registration cancelled");

        assertThat(response.getStatus()).isEqualTo("CANCELLED");
        verify(gateway).cancel("123", "Registration cancelled");
        verify(authorizations).markStatusIfPending(registrationId, "CANCELLED");
    }

    @Test
    void aPaidLinkIsReportedInsteadOfBeingOverwritten() {
        UUID registrationId = UUID.randomUUID();
        PaymentProvider gateway = mock(PaymentProvider.class);
        when(authorizations.findByRegistrationIdForUpdate(registrationId))
                .thenReturn(Optional.of(row(registrationId, "PENDING", "123")));
        when(providers.require("PAYOS")).thenReturn(gateway);
        when(gateway.inspect("123"))
                .thenReturn(Optional.of(new Snapshot(Snapshot.PAID, new BigDecimal("5000"), "FT-1")));
        when(transactions.findPending(registrationId)).thenReturn(mock(com.prestigeplanner.payment.entity.PendingTransaction.class));

        PaymentCancellationResponse response = service.cancel(registrationId, "Registration cancelled");

        assertThat(response.getStatus()).isEqualTo("PAID");
        verify(gateway, never()).cancel(anyString(), anyString());
        verify(authorizations, never()).markStatusIfPending(registrationId, "CANCELLED");
    }

    @Test
    void aSettledRowIsAlreadyTerminal() {
        UUID registrationId = UUID.randomUUID();
        when(authorizations.findByRegistrationIdForUpdate(registrationId))
                .thenReturn(Optional.of(row(registrationId, "SUCCEEDED", "123")));

        PaymentCancellationResponse response = service.cancel(registrationId, "Registration cancelled");

        assertThat(response.getStatus()).isEqualTo("PAID");
        verifyNoInteractions(providers);
    }

    @Test
    void aRowWaitingForReviewIsNotCancelledOrGivenAnotherLink() {
        UUID registrationId = UUID.randomUUID();
        when(authorizations.findByRegistrationIdForUpdate(registrationId))
                .thenReturn(Optional.of(row(registrationId, "NEEDS_REVIEW", "123")));

        PaymentCancellationResponse response = service.cancel(registrationId, "Registration cancelled");

        assertThat(response.getStatus()).isEqualTo("NEEDS_REVIEW");
        verifyNoInteractions(providers);
    }

    @Test
    void noAuthorizationMeansThereIsNothingToCancel() {
        UUID registrationId = UUID.randomUUID();
        when(authorizations.findByRegistrationIdForUpdate(registrationId)).thenReturn(Optional.empty());

        PaymentCancellationResponse response = service.cancel(registrationId, "Registration cancelled");

        assertThat(response.getStatus()).isEqualTo("NO_PAYMENT");
        verifyNoInteractions(providers);
    }

    @Test
    void anUnreachableGatewayLeavesTheLinkPending() {
        UUID registrationId = UUID.randomUUID();
        PaymentProvider gateway = mock(PaymentProvider.class);
        when(authorizations.findByRegistrationIdForUpdate(registrationId))
                .thenReturn(Optional.of(row(registrationId, "PENDING", "123")));
        when(providers.require("PAYOS")).thenReturn(gateway);
        when(gateway.inspect("123")).thenThrow(new IllegalStateException("gateway down"));

        PaymentCancellationResponse response = service.cancel(registrationId, "Registration cancelled");

        assertThat(response.getStatus()).isEqualTo("CANCEL_FAILED");
        verify(gateway, never()).cancel(anyString(), anyString());
        verify(authorizations, never()).markStatusIfPending(registrationId, "CANCELLED");
    }

    private static PaymentAuthorization row(UUID registrationId, String status, String orderCode) {
        return PaymentAuthorization.builder()
                .id(UUID.randomUUID())
                .registrationId(registrationId)
                .amount(new BigDecimal("5000"))
                .provider("PAYOS")
                .status(status)
                .providerOrderCode(orderCode)
                .build();
    }
}
