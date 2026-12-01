package com.prestigeplanner.marketplace.unit;

import com.prestigeplanner.marketplace.client.EventDirectoryClient;
import com.prestigeplanner.marketplace.client.EventDirectoryClient.EventDetails;
import com.prestigeplanner.marketplace.controller.MarketplaceController;
import com.prestigeplanner.marketplace.entity.ServiceBooking;
import com.prestigeplanner.marketplace.repository.ServiceBookingRepository;
import com.prestigeplanner.marketplace.security.TrustedIdentity;
import com.prestigeplanner.marketplace.service.impl.MarketplaceServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class BookingListEndpointTest {
    private static final String BASE = "/api/v1/marketplace/bookings";
    private static final String EVENT = "d98b21d9-a710-40f5-8087-e1f6ef692ecd";
    private final ServiceBookingRepository bookings = mock(ServiceBookingRepository.class);
    private final EventDirectoryClient events = mock(EventDirectoryClient.class);
    private MockMvc mvc;

    @BeforeEach
    void setup() {
        var identity = mock(TrustedIdentity.class);
        var jwt = mock(Jwt.class);
        when(identity.require(any())).thenReturn(jwt);
        when(jwt.getClaimAsString("role")).thenReturn("ORGANIZER");
        when(jwt.getClaimAsString("userId")).thenReturn("owner");
        var service = new MarketplaceServiceImpl(null, bookings, null, null, null, null, null, events);
        mvc = MockMvcBuilders.standaloneSetup(
                new MarketplaceController(service, identity, null, null, null, null)).build();
    }

    @Test
    void filtersByEventAndAuthenticatedOwnerIgnoringSpoofedOrganizer() throws Exception {
        when(events.getEvent(EVENT)).thenReturn(event(EVENT, "owner"));
        when(bookings.findByOrganizerIdAndEventIdOrderByCreatedAtDesc("owner", EVENT))
                .thenReturn(List.of(booking("matching", EVENT)));
        mvc.perform(get(BASE).param("eventId", EVENT).param("organizerId", "other"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].id").value("matching"));
        verify(bookings).findByOrganizerIdAndEventIdOrderByCreatedAtDesc("owner", EVENT);
        verifyNoMoreInteractions(bookings);
    }

    @Test
    void newOwnedEventReturnsEmptyList() throws Exception {
        when(events.getEvent(EVENT)).thenReturn(event(EVENT, "owner"));
        when(bookings.findByOrganizerIdAndEventIdOrderByCreatedAtDesc("owner", EVENT)).thenReturn(List.of());
        mvc.perform(get(BASE).param("eventId", EVENT))
                .andExpect(status().isOk()).andExpect(content().json("[]"));
        verify(bookings).findByOrganizerIdAndEventIdOrderByCreatedAtDesc("owner", EVENT);
        verifyNoMoreInteractions(bookings);
    }

    @Test
    void omittedEventPreservesPersonalListWithoutEventLookup() throws Exception {
        when(bookings.findByOrganizerIdOrderByCreatedAtDesc("owner"))
                .thenReturn(List.of(booking("one", EVENT), booking("two", "another-event")));
        mvc.perform(get(BASE)).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(2));
        verifyNoInteractions(events);
    }

    @Test
    void rejectsForeignEventBeforeReadingBookings() throws Exception {
        when(events.getEvent(EVENT)).thenReturn(event(EVENT, "other"));
        mvc.perform(get(BASE).param("eventId", EVENT)).andExpect(status().isBadRequest());
        verifyNoInteractions(bookings);
    }

    @Test
    void rejectsMismatchedEventResponse() throws Exception {
        when(events.getEvent(EVENT)).thenReturn(event("another-event", "owner"));
        mvc.perform(get(BASE).param("eventId", EVENT)).andExpect(status().isBadRequest());
        verifyNoInteractions(bookings);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "invalid", "1-1-1-1-1"})
    void invalidEventNeverFallsBackToAllBookings(String eventId) throws Exception {
        mvc.perform(get(BASE).param("eventId", eventId)).andExpect(status().isBadRequest());
        verifyNoInteractions(events, bookings);
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 503})
    void missingEventOrUnavailableDirectoryNeverReturnsUnfilteredBookings(int statusCode) throws Exception {
        when(events.getEvent(EVENT)).thenThrow(new ResponseStatusException(HttpStatus.valueOf(statusCode)));
        mvc.perform(get(BASE).param("eventId", EVENT)).andExpect(status().is(statusCode));
        verifyNoInteractions(bookings);
    }

    private EventDetails event(String id, String owner) {
        return new EventDetails(id, owner, "Event", "DRAFT", null, null, null,
                Instant.parse("2026-12-10T09:00:00Z"), Instant.parse("2026-12-10T12:00:00Z"));
    }

    private ServiceBooking booking(String id, String eventId) {
        return ServiceBooking.builder().id(id).organizerId("owner").eventId(eventId).build();
    }
}
