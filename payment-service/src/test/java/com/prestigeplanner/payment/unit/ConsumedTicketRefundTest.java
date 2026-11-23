package com.prestigeplanner.payment.unit;

import com.prestigeplanner.payment.entity.EscrowHold;
import com.prestigeplanner.payment.repository.*;
import com.prestigeplanner.payment.service.EscrowService;
import com.prestigeplanner.payment.service.JournalService;
import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class ConsumedTicketRefundTest {
    @Test void consumedTicketCannotBeFrozenOrRefunded() {
        var holds = mock(EscrowHoldRepository.class);
        var journal = mock(JournalService.class);
        var escrow = new EscrowService(holds, journal, mock(OrganizerFinanceBalanceRepository.class),
                mock(PaymentSettingsRepository.class), mock(PaymentTransactionRepository.class),
                mock(PaymentAuthorizationRepository.class), null, null);
        UUID registration = UUID.randomUUID();
        var hold = EscrowHold.builder().id(UUID.randomUUID()).registrationId(registration)
                .status("HELD").consumedAmount(BigDecimal.ONE).build();
        when(holds.findByRegistrationId(registration)).thenReturn(Optional.of(hold));
        assertThatThrownBy(() -> escrow.freezeForRefund(registration, "refund"))
                .isInstanceOfSatisfying(ResponseStatusException.class, ex -> {
                    assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(ex.getReason()).isEqualTo("Tiền vé đã được dùng để thanh toán nhà cung cấp; xử lý thủ công");
                });
        assertThatThrownBy(() -> escrow.refund(registration, null, "refund"))
                .isInstanceOf(ResponseStatusException.class);
        verifyNoInteractions(journal);
    }
}
