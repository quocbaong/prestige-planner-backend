package com.prestigeplanner.marketplace.integration;

import com.prestigeplanner.marketplace.entity.ServiceBooking;
import com.prestigeplanner.marketplace.repository.ServiceBookingRepository;
import com.prestigeplanner.marketplace.service.BookingCommandService;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;
import java.time.Instant;
import java.util.Optional;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BookingCancellationTimeTest {
    @Test
    void cancellationSetsTimeOnceAndRepeatedRequestPreservesIt() {
        var repository = mock(ServiceBookingRepository.class);
        var booking = ServiceBooking.builder().id("booking-1").organizerId("organizer-1").vendorId("vendor-1").status("REQUESTED").build();
        when(repository.findForUpdate("booking-1")).thenReturn(Optional.of(booking));
        when(repository.save(booking)).thenReturn(booking);
        var jwt = mock(Jwt.class);
        when(jwt.getClaimAsString("userId")).thenReturn("organizer-1");
        when(jwt.getClaimAsString("role")).thenReturn("ORGANIZER");
        var service = new BookingCommandService(repository);
        Instant before = Instant.now();
        service.updateStatus("booking-1", "CANCELLED", jwt);
        Instant cancelled = booking.getCancelledAt();
        assertEquals("CANCELLED", booking.getStatus());
        assertNotNull(cancelled);
        assertFalse(cancelled.isBefore(before));
        service.updateStatus("booking-1", "CANCELLED", jwt);
        assertEquals(cancelled, booking.getCancelledAt());
        verify(repository, times(1)).save(booking);
    }
}
