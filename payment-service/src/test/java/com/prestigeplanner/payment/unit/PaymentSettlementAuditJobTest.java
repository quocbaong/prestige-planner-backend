package com.prestigeplanner.payment.unit;

import com.prestigeplanner.payment.entity.PaymentAuthorization;
import com.prestigeplanner.payment.repository.PaymentAuthorizationRepository;
import com.prestigeplanner.payment.service.PaymentReconciliationJob;
import com.prestigeplanner.payment.service.PaymentReconciliationJob.Result;
import com.prestigeplanner.payment.service.PaymentSettlementAuditJob;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PaymentSettlementAuditJobTest {
    private final PaymentAuthorizationRepository authorizations = mock(PaymentAuthorizationRepository.class);
    private final PaymentReconciliationJob reconciliation = mock(PaymentReconciliationJob.class);
    private final PaymentSettlementAuditJob audit =
            new PaymentSettlementAuditJob(authorizations, reconciliation, 30, 200);

    @Test
    void rechecksEveryRecentRowThatWasNotSettled() {
        PaymentAuthorization cancelled = PaymentAuthorization.builder()
                .id(UUID.randomUUID())
                .registrationId(UUID.randomUUID())
                .provider("PAYOS")
                .status("CANCELLED")
                .providerOrderCode("123456")
                .amount(new BigDecimal("5000"))
                .build();
        PaymentAuthorization pending = PaymentAuthorization.builder()
                .id(UUID.randomUUID())
                .registrationId(UUID.randomUUID())
                .provider("PAYOS")
                .status("PENDING")
                .providerOrderCode("654321")
                .amount(new BigDecimal("5000"))
                .build();
        when(authorizations.findRecentUnsettledForAudit(any(), any(), eq(200)))
                .thenReturn(List.of(cancelled, pending));
        when(reconciliation.reconcileForAudit(cancelled)).thenReturn(Result.SETTLED);
        when(reconciliation.reconcileForAudit(pending)).thenReturn(Result.STILL_LIVE);

        audit.auditRecentSettlements();

        verify(authorizations).findRecentUnsettledForAudit(
                org.mockito.ArgumentMatchers.argThat(since -> since.isBefore(Instant.now().minusSeconds(29L * 24 * 3600))),
                any(),
                eq(200));
        verify(reconciliation).reconcileForAudit(cancelled);
        verify(reconciliation).reconcileForAudit(pending);
    }
}
