package com.prestigeplanner.payment.unit;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.payment.client.UserDirectoryClient;
import com.prestigeplanner.payment.dto.response.WithdrawalResponse;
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
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * M3: {@code processWithdrawal} called user-service over blocking HTTP while its {@code @Transactional}
 * database connection was checked out, so a hung peer pinned a pooled connection. These tests pin the
 * boundary from both sides -- the remote lookup runs with no transaction open, and the writes still
 * commit inside exactly one. The service is proxied the way Spring proxies it, otherwise the
 * {@code @Transactional} annotation under test would never take effect.
 */
class WithdrawalTransactionBoundaryTest {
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
    private final PlatformTransactionManager transactionManager = new InMemoryTransactionManager();
    private final PaymentFinanceService service = transactional(new PaymentFinanceService(
            authorizations, transactions, withdrawals, balances, journal, settings, providers, outbox, users,
            new TransactionTemplate(transactionManager), new ObjectMapper(), escrow));

    @Test
    void userServiceLookupRunsWithNoTransactionOpen() {
        UUID withdrawalId = UUID.randomUUID();
        UUID organizerId = UUID.randomUUID();
        UUID processorId = UUID.randomUUID();
        givenPendingWithdrawal(withdrawalId, organizerId, processorId, "COMPLETED", "Transferred");
        when(users.email(organizerId)).thenAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive())
                    .as("the blocking user-service lookup must not hold a pooled database connection")
                    .isFalse();
            return "organizer@example.test";
        });

        service.processWithdrawal(withdrawalId, processorId, "COMPLETED", "Transferred", "FT-2026-0001");

        verify(users).email(organizerId);
    }

    @Test
    void withdrawalWritesStillCommitInsideOneTransaction() {
        UUID withdrawalId = UUID.randomUUID();
        UUID organizerId = UUID.randomUUID();
        UUID processorId = UUID.randomUUID();
        givenPendingWithdrawal(withdrawalId, organizerId, processorId, "COMPLETED", "Transferred");
        when(users.email(organizerId)).thenReturn("organizer@example.test");
        doAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive())
                    .as("the outbox event must commit together with the withdrawal update")
                    .isTrue();
            return 1;
        }).when(outbox).append(any(), any(), any(), any());

        service.processWithdrawal(withdrawalId, processorId, "COMPLETED", "Transferred", "FT-2026-0001");

        verify(outbox).append(any(), any(), any(), any());
    }

    private void givenPendingWithdrawal(UUID withdrawalId, UUID organizerId, UUID processorId,
                                        String status, String note) {
        when(withdrawals.findSnapshotById(withdrawalId)).thenReturn(Optional.of(
                new WithdrawalRepository.WithdrawalSnapshot(withdrawalId, organizerId,
                        new BigDecimal("125000.00"), "Bank", "123456", "Organizer", "PENDING")));
        when(withdrawals.hasProof(withdrawalId)).thenReturn(true);
        when(withdrawals.startProcessing(withdrawalId, processorId, note)).thenReturn(true);
        when(withdrawals.complete(eq(withdrawalId), eq(processorId), eq(note), any(), any(Instant.class)))
                .thenReturn(true);
        when(withdrawals.findResponseById(withdrawalId)).thenReturn(Optional.of(
                WithdrawalResponse.builder().id(withdrawalId).status(status).build()));
    }

    private PaymentFinanceService transactional(PaymentFinanceService target) {
        ProxyFactory factory = new ProxyFactory(target);
        factory.setProxyTargetClass(true);
        TransactionInterceptor interceptor = new TransactionInterceptor();
        interceptor.setTransactionAttributeSource(new AnnotationTransactionAttributeSource());
        interceptor.setTransactionManager(transactionManager);
        factory.addAdvice(interceptor);
        return (PaymentFinanceService) factory.getProxy();
    }

    /** Marks the calling thread as being inside a transaction without managing any resource. */
    private static final class InMemoryTransactionManager extends AbstractPlatformTransactionManager {
        @Override protected Object doGetTransaction() { return new Object(); }
        @Override protected void doBegin(Object transaction, TransactionDefinition definition) { }
        @Override protected void doCommit(DefaultTransactionStatus status) { }
        @Override protected void doRollback(DefaultTransactionStatus status) { }
    }
}
