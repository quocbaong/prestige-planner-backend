package com.prestigeplanner.payment.unit;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.payment.client.BookingUserClient;
import com.prestigeplanner.payment.entity.BookingSettlement;
import com.prestigeplanner.payment.entity.EscrowHold;
import com.prestigeplanner.payment.repository.*;
import com.prestigeplanner.payment.service.BookingAdminFinanceService;
import com.prestigeplanner.payment.service.EscrowService;
import java.math.BigDecimal;
import java.util.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class BookingAdminFinanceServiceTest {
    EscrowHoldRepository holds=mock(EscrowHoldRepository.class);
    BookingSettlementRepository settlements=mock(BookingSettlementRepository.class);
    PaymentAuthorizationRepository authorizations=mock(PaymentAuthorizationRepository.class);
    EscrowService escrow=mock(EscrowService.class);
    BookingUserClient users=mock(BookingUserClient.class);
    PaymentOutboxRepository outbox=mock(PaymentOutboxRepository.class);
    BookingAdminFinanceService service;
    UUID id=UUID.randomUUID(), registration=UUID.randomUUID(), organizer=UUID.randomUUID(), admin=UUID.randomUUID();
    EscrowHold hold;
    @BeforeEach void setup() {
        service=new BookingAdminFinanceService(holds, settlements, authorizations, escrow, users, outbox, new ObjectMapper());
        hold=EscrowHold.builder().id(id).registrationId(registration).organizerId(organizer).bookingId("BKG-1")
                .purpose("SERVICE_BOOKING").amount(BigDecimal.TEN).status("REFUND_PENDING").build();
        when(holds.lockById(id)).thenReturn(Optional.of(hold));
    }
    @Test void noteRequiredAndWrongStateRejected() {
        assertEquals(400, assertThrows(ResponseStatusException.class, () -> service.confirm(id, admin, "  ")).getStatusCode().value());
        hold.setStatus("HELD");
        assertEquals(409, assertThrows(ResponseStatusException.class, () -> service.confirm(id, admin, "note")).getStatusCode().value());
        verifyNoInteractions(escrow, outbox);
    }
    @Test void confirmIsIdempotent() {
        service.confirm(id, admin, "bank reference");
        hold.setStatus("REFUNDED");
        assertEquals("REFUNDED", service.confirm(id, admin, "bank reference").get("status"));
        verify(escrow, times(1)).refund(registration, admin, "bank reference");
        verify(outbox, times(1)).append(any(), eq("marketplace.booking.refunded"), eq(registration), any());
        verify(outbox, times(1)).append(any(), eq("booking.deposit-refunded"), eq(registration), any());
    }
    @Test void onlyClaimWinnerEmitsReminders() throws Exception {
        var claimed = new java.util.concurrent.atomic.AtomicBoolean();
        when(settlements.claimReminder("BKG-1")).thenAnswer(invocation -> claimed.compareAndSet(false, true) ? 1 : 0);
        when(settlements.findById("BKG-1")).thenReturn(Optional.of(BookingSettlement.builder().bookingId("BKG-1")
                .organizerId(organizer).shortfallAmount(BigDecimal.TEN).build()));
        var second = new BookingAdminFinanceService(holds, settlements, authorizations, escrow, users, outbox, new ObjectMapper());
        var start = new java.util.concurrent.CountDownLatch(1);
        var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var first = pool.submit(() -> { start.await(); service.remind("BKG-1"); return null; });
            var other = pool.submit(() -> { start.await(); second.remind("BKG-1"); return null; });
            start.countDown(); first.get(); other.get();
        } finally { pool.shutdownNow(); }
        verify(outbox, times(1)).append(any(), eq("booking.shortfall-reminder"), any(), any());
        verify(outbox, times(1)).append(any(), eq("booking.shortfall-reminder.admin"), any(), any());
    }
    @Test void failedBankLookupIsExplicit() {
        when(holds.findBookingRefunds("REFUND_PENDING")).thenReturn(List.of(hold));
        when(users.bank(organizer)).thenThrow(new IllegalStateException());
        when(users.name(organizer)).thenReturn("Organizer");
        var row=service.refunds("REFUND_PENDING").get(0);
        assertFalse(row.bankAccountAvailable()); assertNull(row.bankName()); assertNull(row.bankAccount()); assertNull(row.bankOwner());
        assertEquals("Organizer", row.organizerName());
    }
}
