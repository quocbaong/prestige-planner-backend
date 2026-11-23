package com.prestigeplanner.marketplace.unit;

import com.prestigeplanner.marketplace.client.EventDirectoryClient;
import com.prestigeplanner.marketplace.entity.ServiceBooking;
import com.prestigeplanner.marketplace.repository.ServiceBookingRepository;
import com.prestigeplanner.marketplace.service.BookingCommandService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BookingLifecycleTest {
    private final ServiceBookingRepository bookings = mock(ServiceBookingRepository.class);
    private final EventDirectoryClient events = mock(EventDirectoryClient.class);
    private final BookingCommandService service = new BookingCommandService(bookings, events, mock(com.prestigeplanner.marketplace.service.BookingLinkCancellationService.class));
    private ServiceBooking booking;

    @BeforeEach
    void setup() {
        booking = ServiceBooking.builder().id("SB-1").organizerId("organizer").vendorId("vendor")
                .eventId("event").status("CONFIRMED").depositPaidAt(Instant.now()).build();
        when(bookings.findForUpdate("SB-1")).thenReturn(Optional.of(booking));
        when(bookings.save(booking)).thenReturn(booking);
    }

    private Jwt actor(String role, String id) {
        return Jwt.withTokenValue("token").header("alg", "none").claim("role", role).claim("userId", id).build();
    }

    private void eventStartingAt(Instant start) {
        when(events.getEvent("event")).thenReturn(new EventDirectoryClient.EventDetails(
                "event", "organizer", "Event", "PUBLISHED", null, null, null, start, start.plusSeconds(3600)));
    }

    @ParameterizedTest
    @CsvSource({"ORGANIZER,organizer", "VENDOR,other", "ADMIN,admin", "ATTENDEE,attendee"})
    void onlyOwnVendorCanStart(String role, String id) {
        assertEquals(403, assertThrows(ResponseStatusException.class,
                () -> service.updateStatus("SB-1", "IN_PROGRESS", actor(role, id))).getStatusCode().value());
        verify(bookings, never()).save(any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"REQUESTED", "ACCEPTED", "IN_PROGRESS", "COMPLETED", "WORK_ACCEPTED", "DISPUTED", "REFUNDED", "CANCELLED"})
    void startRequiresConfirmedEvenWithDeposit(String status) {
        booking.setStatus(status);
        assertEquals(409, assertThrows(ResponseStatusException.class,
                () -> service.updateStatus("SB-1", "IN_PROGRESS", actor("VENDOR", "vendor"))).getStatusCode().value());
        assertEquals(status, booking.getStatus());
    }

    @ParameterizedTest
    @ValueSource(strings = {"ORGANIZER", "VENDOR", "ADMIN", "ATTENDEE"})
    void protectedStatesCannotBePatchedByAnyone(String role) {
        for (String next : new String[]{"COMPLETED", "WORK_ACCEPTED", "DISPUTED", "REFUNDED"}) {
            int code = assertThrows(ResponseStatusException.class,
                    () -> service.updateStatus("SB-1", next, actor(role, role.toLowerCase()))).getStatusCode().value();
            assertTrue(code == 403 || code == 409);
            assertEquals("CONFIRMED", booking.getStatus());
        }
        verify(bookings, never()).save(any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"ORGANIZER", "VENDOR"})
    void ownSideCanCancelEveryAllowedStateBeforeLiveStart(String role) {
        eventStartingAt(Instant.now().plusSeconds(3600));
        booking.setEventStartAt(Instant.now().minusSeconds(3600));
        for (String status : new String[]{"REQUESTED", "ACCEPTED", "CONFIRMED", "IN_PROGRESS"}) {
            booking.setStatus(status);
            booking.setCancelledAt(null);
            service.updateStatus("SB-1", "CANCELLED", actor(role, role.toLowerCase()));
            assertEquals("CANCELLED", booking.getStatus());
            assertEquals(role, booking.getCancelledBy());
            assertNotNull(booking.getCancelledAt());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"ORGANIZER", "VENDOR"})
    void cannotCancelAtOrAfterLiveStart(String role) {
        eventStartingAt(Instant.now());
        booking.setEventStartAt(Instant.now().plusSeconds(3600));
        var error = assertThrows(ResponseStatusException.class,
                () -> service.updateStatus("SB-1", "CANCELLED", actor(role, role.toLowerCase())));
        assertEquals(409, error.getStatusCode().value());
        assertEquals("Sự kiện đã bắt đầu, không thể hủy; vui lòng dùng khiếu nại", error.getReason());
        assertEquals("CONFIRMED", booking.getStatus());
        assertNull(booking.getCancelledAt());
        assertNull(booking.getCancelledBy());
        verify(bookings, never()).save(any());
    }

    @ParameterizedTest
    @CsvSource({"ORGANIZER,other", "VENDOR,other", "ADMIN,admin", "ATTENDEE,attendee"})
    void cancellationRequiresOwnSide(String role, String id) {
        assertEquals(403, assertThrows(ResponseStatusException.class,
                () -> service.updateStatus("SB-1", "CANCELLED", actor(role, id))).getStatusCode().value());
        verifyNoInteractions(events);
        verify(bookings, never()).save(any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"COMPLETED", "WORK_ACCEPTED", "DISPUTED", "REFUNDED"})
    void cancellationRejectsClosedOrAcceptanceStates(String status) {
        booking.setStatus(status);
        assertEquals(409, assertThrows(ResponseStatusException.class,
                () -> service.updateStatus("SB-1", "CANCELLED", actor("ORGANIZER", "organizer"))).getStatusCode().value());
        assertEquals(status, booking.getStatus());
        verifyNoInteractions(events);
    }

    @ParameterizedTest
    @CsvSource({"ORGANIZER,503", "VENDOR,503", "ORGANIZER,400", "VENDOR,400"})
    void unverifiableEventReturns503WithoutMutation(String role, int upstreamStatus) {
        when(events.getEvent("event")).thenThrow(new ResponseStatusException(HttpStatus.valueOf(upstreamStatus)));
        assertEquals(503, assertThrows(ResponseStatusException.class,
                () -> service.updateStatus("SB-1", "CANCELLED", actor(role, role.toLowerCase()))).getStatusCode().value());
        assertEquals("CONFIRMED", booking.getStatus());
        assertNull(booking.getCancelledAt());
        assertNull(booking.getCancelledBy());
        verify(bookings, never()).save(any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"ORGANIZER", "VENDOR"})
    void missingStartFailsClosed(String role) {
        when(events.getEvent("event")).thenReturn(new EventDirectoryClient.EventDetails(
                "event", "organizer", "Event", "PUBLISHED", null, null, null, null, null));
        assertEquals(503, assertThrows(ResponseStatusException.class,
                () -> service.updateStatus("SB-1", "CANCELLED", actor(role, role.toLowerCase()))).getStatusCode().value());
        verify(bookings, never()).save(any());
    }
}
