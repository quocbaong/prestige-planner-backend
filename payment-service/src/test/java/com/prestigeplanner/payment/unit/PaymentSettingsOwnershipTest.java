package com.prestigeplanner.payment.unit;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.payment.client.UserDirectoryClient;
import com.prestigeplanner.payment.provider.PaymentProviderService;
import com.prestigeplanner.payment.repository.OrganizerFinanceBalanceRepository;
import com.prestigeplanner.payment.repository.PaymentAuthorizationRepository;
import com.prestigeplanner.payment.repository.PaymentSettingsRepository;
import com.prestigeplanner.payment.repository.PaymentTransactionRepository;
import com.prestigeplanner.payment.repository.PaymentOutboxRepository;
import com.prestigeplanner.payment.repository.WithdrawalRepository;
import com.prestigeplanner.payment.service.JournalService;
import com.prestigeplanner.payment.service.PaymentFinanceService;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionOperations;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

class PaymentSettingsOwnershipTest {
    @Test
    void rejectsSettingsOwnedByAnotherService() {
        PaymentFinanceService service = new PaymentFinanceService(
                mock(PaymentAuthorizationRepository.class),
                mock(PaymentTransactionRepository.class),
                mock(WithdrawalRepository.class),
                mock(OrganizerFinanceBalanceRepository.class),
                mock(JournalService.class),
                mock(PaymentSettingsRepository.class),
                mock(PaymentProviderService.class),
                mock(PaymentOutboxRepository.class),
                mock(UserDirectoryClient.class),
                mock(TransactionOperations.class),
                new ObjectMapper(),
                mock(com.prestigeplanner.payment.service.EscrowService.class));

        assertThatThrownBy(() -> service.updatePaymentSettings(Map.of("security.sessionTimeout", "30")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("not owned by Payment");
    }
}
