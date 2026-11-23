package com.prestigeplanner.payment.unit;

import com.prestigeplanner.payment.client.EventDirectoryClient;
import com.prestigeplanner.payment.client.EventDirectoryClient.EventSnapshot;
import com.prestigeplanner.payment.entity.EscrowHold;
import com.prestigeplanner.payment.entity.LedgerAccount;
import com.prestigeplanner.payment.entity.PaymentAuthorization;
import com.prestigeplanner.payment.repository.*;
import com.prestigeplanner.payment.service.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.web.server.ResponseStatusException;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class TicketReleaseGateTest {
    EscrowHoldRepository holds = mock(EscrowHoldRepository.class);
    PaymentAuthorizationRepository auths = mock(PaymentAuthorizationRepository.class);
    PaymentSettingsRepository settings = mock(PaymentSettingsRepository.class);
    JournalService journal = mock(JournalService.class);
    EventDirectoryClient events = mock(EventDirectoryClient.class);
    TransactionOperations tx = mock(TransactionOperations.class);
    UUID event = UUID.randomUUID(), organizer = UUID.randomUUID(), payment = UUID.randomUUID(), id = UUID.randomUUID();
    EscrowService service = new EscrowService(holds, journal, mock(OrganizerFinanceBalanceRepository.class), settings,
            mock(PaymentTransactionRepository.class), auths, events, tx);

    @SuppressWarnings("unchecked")
    void setup(String consumed) {
        var hold = EscrowHold.builder().id(id).registrationId(payment).organizerId(organizer).purpose("TICKET_ORDER")
                .status("HELD").amount(new BigDecimal("100")).consumedAmount(new BigDecimal(consumed)).build();
        when(holds.findById(id)).thenReturn(Optional.of(hold));
        when(auths.findByRegistrationId(payment)).thenReturn(Optional.of(PaymentAuthorization.builder().eventId(event).build()));
        when(events.get(event)).thenReturn(new EventSnapshot(event, organizer, "Event", "COMPLETED", Instant.now().minusSeconds(100), Instant.now().minusSeconds(1)));
        when(settings.findPaymentOwned()).thenReturn(Map.of("finance.commissionRate", "10"));
        when(tx.execute(any())).thenAnswer(a -> ((TransactionCallback<Object>) a.getArgument(0)).doInTransaction(null));
        when(holds.findHeldIdsByEventId(event)).thenReturn(List.of(id));
        when(journal.postEntry(anyString(), anyString(), any(), anyString(), anyString(), anyList())).thenReturn(UUID.randomUUID());
        when(holds.markTicketReleased(eq(id), any(), any(), any())).thenReturn(1);
    }

    @Test void heldDepositBlocksEventAndIndividualRelease() {
        setup("0");
        when(holds.hasHeldBookingDeposit(event)).thenReturn(true);
        assertThatThrownBy(() -> service.releaseEvent(event, UUID.randomUUID(), "release"))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> assertThat(e.getReason()).isEqualTo("Còn đơn dịch vụ của sự kiện chưa nghiệm thu"));
        assertThatThrownBy(() -> service.release(id, UUID.randomUUID(), "release"))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> assertThat(e.getReason()).isEqualTo("Còn đơn dịch vụ của sự kiện chưa nghiệm thu"));
        verifyNoInteractions(journal);
    }

    @Test void partiallyConsumedTicketPaysOnlyRemainingNet() {
        setup("20");
        var release = service.releaseEvent(event, UUID.randomUUID(), "release").get(0);
        assertThat(release.fee()).isEqualByComparingTo("10");
        assertThat(release.net()).isEqualByComparingTo("70");
    }

    @Test void fullyConsumedTicketCannotBeReleased() {
        setup("100");
        assertThatThrownBy(() -> service.release(id, UUID.randomUUID(), "release")).isInstanceOf(ResponseStatusException.class);
        verifyNoInteractions(journal);
    }

    @Test void feeIsCappedAtRemainingEscrowWhenRateIncreases() {
        setup("90");
        when(settings.findPaymentOwned()).thenReturn(Map.of("finance.commissionRate", "20"));
        var release = service.release(id, UUID.randomUUID(), "release");
        assertThat(release.fee()).isEqualByComparingTo("10");
        assertThat(release.net()).isEqualByComparingTo("0");
        verify(holds).markTicketReleased(eq(id), argThat(x -> x.compareTo(new BigDecimal("10")) == 0),
                argThat(x -> x.signum() == 0), eq(new BigDecimal("90")));
        verify(journal).postEntry(eq("ESCROW_RELEASE"), eq("ESCROW_HOLD"), eq(id), anyString(), anyString(),
                argThat(postings -> postings.size() == 2
                        && postings.stream().anyMatch(p -> p.account() == LedgerAccount.ESCROW_LIABILITY
                                && p.debit().compareTo(new BigDecimal("10")) == 0)
                        && postings.stream().anyMatch(p -> p.account() == LedgerAccount.PLATFORM_FEE_REVENUE
                                && p.credit().compareTo(new BigDecimal("10")) == 0)));
    }
}
