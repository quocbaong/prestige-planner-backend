package com.prestigeplanner.payment.unit;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.payment.client.BookingUserClient;
import com.prestigeplanner.payment.client.EventDirectoryClient;
import com.prestigeplanner.payment.client.EventDirectoryClient.EventSnapshot;
import com.prestigeplanner.payment.client.MarketplaceBookingClient;
import com.prestigeplanner.payment.client.MarketplaceBookingClient.Eligibility;
import com.prestigeplanner.payment.entity.BookingSettlement;
import com.prestigeplanner.payment.entity.EscrowHold;
import com.prestigeplanner.payment.entity.PaymentAuthorization;
import com.prestigeplanner.payment.repository.*;
import com.prestigeplanner.payment.service.BookingAdminFinanceService;
import com.prestigeplanner.payment.service.EscrowService;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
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

    @Test void bookingEscrowsUseDynamicEscrowFeeAndMarketplaceEligibility() {
        UUID vendor = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();
        EventDirectoryClient events = mock(EventDirectoryClient.class);
        MarketplaceBookingClient marketplace = mock(MarketplaceBookingClient.class);
        var fullService = new BookingAdminFinanceService(
                holds, settlements, authorizations, escrow, users, outbox, new ObjectMapper(), events, marketplace);

        EscrowHold heldDeposit = EscrowHold.builder()
                .id(id).registrationId(registration).organizerId(organizer).vendorId(vendor)
                .bookingId("BKG-1").purpose("SERVICE_BOOKING").payeeType("VENDOR").paymentKind("DEPOSIT")
                .amount(new BigDecimal("3000000")).status("HELD").heldAt(Instant.now()).build();

        when(holds.findBookingEscrowHolds("HELD", PageRequest.of(0, 20)))
                .thenReturn(new PageImpl<>(List.of(heldDeposit), PageRequest.of(0, 20), 1));
        when(authorizations.findByRegistrationId(registration))
                .thenReturn(Optional.of(PaymentAuthorization.builder().registrationId(registration).eventId(eventId).build()));
        when(events.get(eventId)).thenReturn(new EventSnapshot(
                eventId, organizer, "Tech Summit", "PUBLISHED", Instant.now(), Instant.now().plusSeconds(3600)));
        when(users.name(organizer)).thenReturn("BTC A");
        when(users.name(vendor)).thenReturn("NCC B");
        // Dynamic commission rate configured in Admin Settings (e.g. 12% -> 360,000 fee, 2,640,000 net)
        when(escrow.fee(new BigDecimal("3000000"))).thenReturn(new BigDecimal("360000"));
        when(marketplace.eligibility("BKG-1")).thenReturn(new Eligibility(
                "BKG-1", "CONFIRMED", eventId, organizer, vendor,
                new BigDecimal("10000000"), new BigDecimal("3000000"), registration, "WAIT", null));

        var page = fullService.bookingEscrows("HELD", 0, 20);
        assertEquals(1, page.totalElements());
        var row = page.content().get(0);
        assertEquals("BKG-1", row.bookingId());
        assertEquals("Tech Summit", row.eventTitle());
        assertEquals("BTC A", row.organizerName());
        assertEquals("NCC B", row.vendorName());
        assertEquals(0, new BigDecimal("360000").compareTo(row.feeAmount()));
        assertEquals(0, new BigDecimal("2640000").compareTo(row.netAmount()));
        assertFalse(row.settleEligible());
        assertEquals("WAIT", row.settlementOutcome());

        // Once work is accepted, settleEligible flips to true
        when(marketplace.eligibility("BKG-1")).thenReturn(new Eligibility(
                "BKG-1", "WORK_ACCEPTED", eventId, organizer, vendor,
                new BigDecimal("10000000"), new BigDecimal("3000000"), registration, "SETTLE", null));
        var readyRow = fullService.bookingEscrows("HELD", 0, 20).content().get(0);
        assertTrue(readyRow.settleEligible());
        assertEquals("SETTLE", readyRow.settlementOutcome());
    }

    @Test void bookingEscrowsPreservePersistedFeeOnReleasedAndZeroOnRefund() {
        EscrowHold released = EscrowHold.builder()
                .id(id).registrationId(registration).organizerId(organizer).vendorId(UUID.randomUUID())
                .bookingId("BKG-2").purpose("SERVICE_BOOKING").amount(new BigDecimal("1500000"))
                .feeAmount(new BigDecimal("30000")).netAmount(new BigDecimal("1470000"))
                .status("RELEASED").build();
        when(holds.findBookingEscrowHolds("RELEASED", PageRequest.of(0, 20)))
                .thenReturn(new PageImpl<>(List.of(released), PageRequest.of(0, 20), 1));
        when(settlements.findById("BKG-2")).thenReturn(Optional.of(
                BookingSettlement.builder()
                        .bookingId("BKG-2")
                        .outcome("SETTLED")
                        .depositAmount(new BigDecimal("1500000"))
                        .takenFromTickets(new BigDecimal("3500000"))
                        .shortfallAmount(BigDecimal.ZERO)
                        .feeAmount(new BigDecimal("100000"))
                        .netAmount(new BigDecimal("4900000"))
                        .build()));

        var releasedRow = service.bookingEscrows("RELEASED", 0, 20).content().get(0);
        assertEquals(0, new BigDecimal("3500000").compareTo(releasedRow.takenFromTickets()));
        assertEquals(0, new BigDecimal("100000").compareTo(releasedRow.feeAmount()));
        assertEquals(0, new BigDecimal("4900000").compareTo(releasedRow.netAmount()));
        assertEquals("SETTLED", releasedRow.settlementOutcome());

        when(holds.findBookingEscrowHolds("REFUND_PENDING", PageRequest.of(0, 20)))
                .thenReturn(new PageImpl<>(List.of(hold), PageRequest.of(0, 20), 1));
        var refundRow = service.bookingEscrows("REFUND_PENDING", 0, 20).content().get(0);
        assertEquals(0, BigDecimal.ZERO.compareTo(refundRow.takenFromTickets()));
        assertEquals(0, BigDecimal.ZERO.compareTo(refundRow.feeAmount()));
        assertEquals(0, BigDecimal.ZERO.compareTo(refundRow.netAmount()));
    }
}
