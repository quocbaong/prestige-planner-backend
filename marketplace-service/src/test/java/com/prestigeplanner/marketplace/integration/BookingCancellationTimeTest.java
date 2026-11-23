package com.prestigeplanner.marketplace.integration;

import com.prestigeplanner.marketplace.entity.ServiceBooking;
import com.prestigeplanner.marketplace.client.EventDirectoryClient;
import com.prestigeplanner.marketplace.repository.ServiceBookingRepository;
import com.prestigeplanner.marketplace.service.BookingCommandService;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;
import java.time.Instant;
import java.util.Optional;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BookingCancellationTimeTest {
    @Test
    void vendorNeedsPaymentEventBeforeStartingWork() {
        var repository = mock(ServiceBookingRepository.class);
        var booking = ServiceBooking.builder().id("booking-1").vendorId("vendor-1").status("ACCEPTED").build();
        when(repository.findForUpdate("booking-1")).thenReturn(Optional.of(booking));
        when(repository.save(booking)).thenReturn(booking);
        var jwt = mock(Jwt.class);
        when(jwt.getClaimAsString("userId")).thenReturn("vendor-1");
        when(jwt.getClaimAsString("role")).thenReturn("VENDOR");
        var service = new BookingCommandService(repository, mock(EventDirectoryClient.class), mock(com.prestigeplanner.marketplace.service.BookingLinkCancellationService.class));
        assertEquals(409, assertThrows(ResponseStatusException.class,
                () -> service.updateStatus("booking-1", "IN_PROGRESS", jwt)).getStatusCode().value());
        booking.setStatus("CONFIRMED");
        assertThrows(ResponseStatusException.class, () -> service.updateStatus("booking-1", "IN_PROGRESS", jwt));
        booking.setDepositPaidAt(Instant.now());
        assertEquals("IN_PROGRESS", service.updateStatus("booking-1", "IN_PROGRESS", jwt).getStatus());
        assertThrows(ResponseStatusException.class, () -> service.updateStatus("booking-1", "COMPLETED", jwt));
    }

    @Test
    void cancellationSetsTimeOnceAndRepeatedRequestPreservesIt() {
        var repository = mock(ServiceBookingRepository.class);
        var booking = ServiceBooking.builder().id("booking-1").organizerId("organizer-1").vendorId("vendor-1").status("REQUESTED").build();
        when(repository.findForUpdate("booking-1")).thenReturn(Optional.of(booking));
        when(repository.save(booking)).thenReturn(booking);
        var jwt = mock(Jwt.class);
        when(jwt.getClaimAsString("userId")).thenReturn("organizer-1");
        when(jwt.getClaimAsString("role")).thenReturn("ORGANIZER");
        var events = mock(EventDirectoryClient.class);
        booking.setEventId("event-1");
        when(events.getEvent("event-1")).thenReturn(new EventDirectoryClient.EventDetails(
                "event-1", "organizer-1", "Event", "PUBLISHED", null, null, null,
                Instant.now().plusSeconds(3600), Instant.now().plusSeconds(7200)));
        var service = new BookingCommandService(repository, events, mock(com.prestigeplanner.marketplace.service.BookingLinkCancellationService.class));
        Instant before = Instant.now();
        service.updateStatus("booking-1", "CANCELLED", jwt);
        Instant cancelled = booking.getCancelledAt();
        assertEquals("CANCELLED", booking.getStatus());
        assertEquals("ORGANIZER", booking.getCancelledBy());
        assertNotNull(cancelled);
        assertFalse(cancelled.isBefore(before));
        service.updateStatus("booking-1", "CANCELLED", jwt);
        assertEquals(cancelled, booking.getCancelledAt());
        verify(events, times(1)).getEvent("event-1");
        verify(repository, times(1)).save(booking);
    }
}
