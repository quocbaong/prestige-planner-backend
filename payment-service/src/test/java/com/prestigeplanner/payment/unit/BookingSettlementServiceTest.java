package com.prestigeplanner.payment.unit;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.payment.client.MarketplaceBookingClient;
import com.prestigeplanner.payment.client.MarketplaceBookingClient.Eligibility;
import com.prestigeplanner.payment.entity.*;
import com.prestigeplanner.payment.repository.*;
import com.prestigeplanner.payment.service.*;
import java.math.BigDecimal;
import java.util.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionOperations;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class BookingSettlementServiceTest {
    MarketplaceBookingClient marketplace = mock(MarketplaceBookingClient.class);
    EscrowHoldRepository holds = mock(EscrowHoldRepository.class);
    BookingSettlementRepository settlements = mock(BookingSettlementRepository.class);
    EscrowService escrow = mock(EscrowService.class);
    JournalService journal = mock(JournalService.class);
    VendorFinanceBalanceRepository balances = mock(VendorFinanceBalanceRepository.class);
    PaymentTransactionRepository transactions = mock(PaymentTransactionRepository.class);
    PaymentOutboxRepository outbox = mock(PaymentOutboxRepository.class);
    TransactionOperations tx = mock(TransactionOperations.class);
    BookingSettlementService service;
    UUID event = UUID.randomUUID(), organizer = UUID.randomUUID(), vendor = UUID.randomUUID(), payment = UUID.randomUUID();
    EscrowHold deposit, ticket;
    static BigDecimal n(String s) { return new BigDecimal(s); }
    Eligibility eligibility(String outcome) { return new Eligibility("BKG-1", "WORK_ACCEPTED", event, organizer, vendor,
            n("30"), n("10"), payment, outcome, "L? do"); }

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setup() {
        when(tx.execute(any())).thenAnswer(a -> ((TransactionCallback<Object>) a.getArgument(0)).doInTransaction(null));
        service = new BookingSettlementService(marketplace, holds, settlements, escrow, journal, balances, transactions, outbox, new ObjectMapper(), tx);
        deposit = EscrowHold.builder().id(UUID.randomUUID()).registrationId(payment).bookingId("BKG-1")
                .organizerId(organizer).vendorId(vendor).purpose("SERVICE_BOOKING").paymentKind("DEPOSIT").amount(n("10")).status("HELD").build();
        ticket = EscrowHold.builder().id(UUID.randomUUID()).amount(n("100")).consumedAmount(BigDecimal.ZERO).build();
        when(holds.lockByPaymentId(payment)).thenReturn(Optional.of(deposit));
        when(settlements.insertIfNew("BKG-1")).thenReturn(1);
        when(escrow.releaseBooking(eq(deposit), anyString())).thenReturn(new EscrowService.EscrowRelease(deposit.getId(), payment, "RELEASED", n("10"), n("1"), n("9")));
        when(escrow.fee(any())).thenAnswer(a -> ((BigDecimal)a.getArgument(0)).multiply(n("0.10")));
        when(holds.consume(any(), any(), any(), any())).thenReturn(1);
        when(journal.post(anyString(), anyString(), any(), anyString(), anyString(), anyList())).thenReturn(true);
    }
    @Test void exampleSettlesAndNotifiesWithDistinctAmounts() {
        when(marketplace.eligibility("BKG-1")).thenReturn(eligibility("SETTLE"));
        when(holds.lockHeldTickets(event, organizer)).thenReturn(List.of(ticket));
        var result = service.settle("BKG-1");
        assertEquals(0, result.settlement().getNetAmount().compareTo(n("27")));
        assertEquals(0, result.settlement().getTakenFromTickets().compareTo(n("20")));
        verify(holds).consume(eq(ticket.getId()), eq(n("20")), eq(BigDecimal.ZERO), any());
        verify(balances).credit(eq(vendor), argThat(x -> x.compareTo(n("30")) == 0), argThat(x -> x.compareTo(n("27")) == 0));
        verify(outbox).append(any(), eq("booking.settled"), eq(payment), argThat(x -> x.contains("vendorAmount") && x.contains("organizerAmount")));
        verify(outbox, never()).append(any(), eq("booking.shortfall-requested"), any(), any());
    }
    @Test void shortfallIsRecordedAndRequested() {
        when(marketplace.eligibility("BKG-1")).thenReturn(eligibility("SETTLE"));
        ticket.setAmount(n("10")); when(holds.lockHeldTickets(event, organizer)).thenReturn(List.of(ticket));
        var result = service.settle("BKG-1");
        assertEquals(0, result.settlement().getTakenFromTickets().compareTo(n("9")));
        assertEquals(0, result.settlement().getShortfallAmount().compareTo(n("11")));
        verify(outbox).append(any(), eq("booking.shortfall-requested"), any(), any());
        verify(outbox).append(any(), eq("marketplace.booking.settled"), any(), any());
    }
    @Test void fractionalAvailabilityIsFlooredAfterSummingHolds() {
        when(marketplace.eligibility("BKG-1")).thenReturn(eligibility("SETTLE"));
        ticket.setAmount(n("15"));
        EscrowHold second = EscrowHold.builder().id(UUID.randomUUID()).amount(n("5"))
                .consumedAmount(BigDecimal.ZERO).build();
        when(holds.lockHeldTickets(event, organizer)).thenReturn(List.of(ticket, second));
        var result = service.settle("BKG-1");
        assertEquals(0, result.settlement().getTakenFromTickets().compareTo(n("18")));
        assertEquals(0, result.settlement().getShortfallAmount().compareTo(n("2")));
        verify(holds).consume(eq(ticket.getId()), eq(n("13.50")), eq(BigDecimal.ZERO), any());
        verify(holds).consume(eq(second.getId()), eq(n("4.50")), eq(BigDecimal.ZERO), any());
    }
    @Test void fractionalLeftoverStaysWithOrganizer() {
        when(marketplace.eligibility("BKG-1")).thenReturn(eligibility("SETTLE"));
        ticket.setAmount(n("15"));
        when(holds.lockHeldTickets(event, organizer)).thenReturn(List.of(ticket));
        var result = service.settle("BKG-1");
        assertEquals(0, result.settlement().getTakenFromTickets().compareTo(n("13")));
        assertEquals(0, result.settlement().getShortfallAmount().compareTo(n("7")));
        verify(holds).consume(eq(ticket.getId()), eq(n("13")), eq(BigDecimal.ZERO), any());
    }
    @Test void existingSettlementDoesNothing() {
        var row = BookingSettlement.builder().bookingId("BKG-1").outcome("SETTLED").build();
        when(settlements.findById("BKG-1")).thenReturn(Optional.of(row));
        assertSame(row, service.settle("BKG-1").settlement());
        verifyNoInteractions(marketplace, escrow, journal, outbox);
    }
    @Test void forfeitureReleasesOnlyDeposit() {
        when(marketplace.eligibility("BKG-1")).thenReturn(eligibility("FORFEIT"));
        var result = service.settle("BKG-1");
        assertEquals("FORFEITED", result.outcome());
        assertEquals(0, result.settlement().getTakenFromTickets().signum());
        verify(outbox).append(any(), eq("booking.deposit-forfeited"), any(), any());
        verify(journal, never()).post(anyString(), anyString(), any(), anyString(), anyString(), anyList());
    }
    @Test void refundFreezesOnce() {
        when(marketplace.eligibility("BKG-1")).thenReturn(eligibility("REFUND"));
        when(escrow.freezeForRefund(payment, "L? do")).thenReturn("REFUND_PENDING");
        assertEquals("REFUND", service.settle("BKG-1").outcome());
        verify(outbox).append(any(), eq("booking.deposit-refund-pending"), any(), any());
        deposit.setStatus("REFUND_PENDING"); service.settle("BKG-1");
        verify(outbox, times(1)).append(any(), eq("booking.deposit-refund-pending"), any(), any());
    }
    @Test void unavailableMarketplaceMovesNothing() {
        when(marketplace.eligibility("BKG-1")).thenThrow(new IllegalStateException("unavailable"));
        assertThrows(IllegalStateException.class, () -> service.settle("BKG-1"));
        verifyNoInteractions(holds, escrow, journal, outbox);
    }
}
