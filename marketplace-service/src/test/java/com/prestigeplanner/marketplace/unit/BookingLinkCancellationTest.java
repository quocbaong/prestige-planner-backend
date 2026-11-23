package com.prestigeplanner.marketplace.unit;

import com.prestigeplanner.marketplace.client.EventDirectoryClient;
import com.prestigeplanner.marketplace.client.PaymentClient;
import com.prestigeplanner.marketplace.entity.ServiceBooking;
import com.prestigeplanner.marketplace.repository.ServiceBookingRepository;
import com.prestigeplanner.marketplace.service.BookingCommandService;
import com.prestigeplanner.marketplace.service.BookingLinkCancellationService;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.time.Instant;
import java.util.Optional;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class BookingLinkCancellationTest {
    @Test void reservesDeterministicIdWhenAuthorizationRolledBack() {
        var bookings = mock(ServiceBookingRepository.class);
        var payments = mock(PaymentClient.class);
        var manager = mock(PlatformTransactionManager.class);
        var links = new BookingLinkCancellationService(bookings, payments, manager);
        var booking = ServiceBooking.builder().id("B1").status("ACCEPTED").build();
        String id = com.prestigeplanner.marketplace.service.BookingPaymentService.paymentId("B1", "DEPOSIT");
        when(bookings.reserveCancellationDepositId("B1", id)).thenReturn(1);
        links.reserveDepositId(booking);
        assertEquals(id, booking.getDepositPaymentId());
    }

    @Test void cancelClosesOpenLinkOnlyAfterCommit() {
        var bookings = mock(ServiceBookingRepository.class);
        var events = mock(EventDirectoryClient.class);
        var payments = mock(PaymentClient.class);
        var manager = mock(PlatformTransactionManager.class);
        when(manager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        var links = new BookingLinkCancellationService(bookings, payments, manager);
        var commands = new BookingCommandService(bookings, events, links);
        var booking = ServiceBooking.builder().id("B1").status("ACCEPTED").organizerId("O1")
                .eventId("E1").depositPaymentId("payment-id").build();
        when(bookings.findForUpdate("B1")).thenReturn(Optional.of(booking));
        when(bookings.save(any())).thenAnswer(call -> call.getArgument(0));
        when(events.getEvent("E1")).thenReturn(new EventDirectoryClient.EventDetails("E1", "O1", "event", "PUBLISHED", null, null, null, Instant.now().plusSeconds(3600), Instant.now().plusSeconds(7200)));
        when(payments.cancel("payment-id")).thenReturn("CANCELLED");
        var jwt = mock(Jwt.class);
        when(jwt.getClaimAsString("role")).thenReturn("ORGANIZER");
        when(jwt.getClaimAsString("userId")).thenReturn("O1");
        TransactionSynchronizationManager.initSynchronization();
        try {
            commands.updateStatus("B1", "CANCELLED", jwt);
            verifyNoInteractions(payments);
            assertEquals("CANCELLED", booking.getStatus());
            TransactionSynchronizationManager.getSynchronizations().forEach(s -> s.afterCommit());
            verify(payments, times(1)).cancel("payment-id");
            verify(bookings).markDepositLinkCancelled("B1", "payment-id");
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }
}
