package com.prestigeplanner.marketplace.unit;

import com.prestigeplanner.marketplace.client.EventDirectoryClient;
import com.prestigeplanner.marketplace.client.EventDirectoryClient.EventDetails;
import com.prestigeplanner.marketplace.dto.request.CreateBookingRequest;
import com.prestigeplanner.marketplace.entity.*;
import com.prestigeplanner.marketplace.repository.*;
import com.prestigeplanner.marketplace.service.impl.MarketplaceServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BookingEventValidationTest {
    private static final String EVENT_ID = "d98b21d9-a710-40f5-8087-e1f6ef692ecd";
    private final ServicePackageRepository packages = mock(ServicePackageRepository.class);
    private final ServiceBookingRepository bookings = mock(ServiceBookingRepository.class);
    private final ServiceRequestRepository requests = mock(ServiceRequestRepository.class);
    private final ServiceProposalRepository proposals = mock(ServiceProposalRepository.class);
    private final EventDirectoryClient events = mock(EventDirectoryClient.class);
    private MarketplaceServiceImpl service;
    private final Instant eventStart = Instant.now().plus(java.time.Duration.ofDays(7));
    private final EventDetails event = new EventDetails(EVENT_ID, "organizer", "Sự kiện thật", "PUBLISHED",
            "Hội trường", "123 Đường A", "Hà Nội", eventStart,
            eventStart.plus(java.time.Duration.ofHours(3)));

    @BeforeEach
    void setUp() {
        service = new MarketplaceServiceImpl(packages, bookings, null, null, null, requests, proposals, events);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "CUSTOM", "EVT-001", "CUSTOM_EVT", "1-1-1-1-1"})
    void rejectsMissingOrInvalidEventId(String eventId) {
        assertStatus(HttpStatus.BAD_REQUEST, () -> create(eventId));
        verifyNoInteractions(events, bookings, packages);
    }

    @Test
    void rejectsForeignEventWithoutSaving() {
        when(events.getEvent(EVENT_ID)).thenReturn(new EventDetails(EVENT_ID, "other", event.title(), event.status(),
                event.venue(), event.address(), event.city(), event.startDate(), event.endDate()));
        assertStatus(HttpStatus.BAD_REQUEST, () -> create(EVENT_ID));
        verifyNoInteractions(bookings, packages);
    }

    @Test
    void missingEventReturns400AndSavesNothing() {
        when(events.getEvent(EVENT_ID)).thenThrow(new ResponseStatusException(HttpStatus.BAD_REQUEST,
                "Vui lòng chọn sự kiện của bạn"));
        assertStatus(HttpStatus.BAD_REQUEST, () -> create(EVENT_ID));
        verifyNoInteractions(bookings, packages);
    }

    @Test
    void unreachableEventServiceReturns503AndSavesNothing() {
        when(events.getEvent(EVENT_ID)).thenThrow(new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE));
        assertStatus(HttpStatus.SERVICE_UNAVAILABLE, () -> create(EVENT_ID));
        verifyNoInteractions(bookings, packages);
    }

    @Test
    void directBookingUsesRealEventAndServerMoney() {
        when(events.getEvent(EVENT_ID)).thenReturn(event);
        when(packages.findById("package")).thenReturn(Optional.of(ServicePackage.builder()
                .id("package").name("Dịch vụ").vendorId("vendor").status("ACTIVE")
                .price(10_000_000L).depositRate(30).build()));
        when(bookings.save(any())).thenAnswer(call -> call.getArgument(0));
        ServiceBooking booking = create(EVENT_ID);
        assertRealEvent(booking);
        assertEquals(10_000_000L, booking.getQuotedPrice());
        assertEquals(3_000_000L, booking.getDepositAmount());
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"CUSTOM_EVT", "EVT-001"})
    void proposalRequiresRealEventBeforeAnyChanges(String eventId) {
        ServiceProposal proposal = proposal(eventId);
        assertStatus(HttpStatus.BAD_REQUEST, () -> service.acceptProposal("proposal", "organizer"));
        assertEquals("PENDING", proposal.getStatus());
        verify(proposals, never()).save(any());
        verify(requests, never()).save(any());
        verifyNoInteractions(bookings, events);
    }

    @Test
    void proposalRejectsForeignEvent() {
        proposal(EVENT_ID);
        when(events.getEvent(EVENT_ID)).thenReturn(event);
        eventForOtherOrganizer();
        assertStatus(HttpStatus.BAD_REQUEST, () -> service.acceptProposal("proposal", "organizer"));
        verify(proposals, never()).save(any());
        verify(requests, never()).save(any());
        verifyNoInteractions(bookings);
    }

    private void eventForOtherOrganizer() {
        when(events.getEvent(EVENT_ID)).thenReturn(new EventDetails(EVENT_ID, "other", event.title(), event.status(),
                event.venue(), event.address(), event.city(), event.startDate(), event.endDate()));
    }

    @Test
    void proposalOutageSavesNothing() {
        proposal(EVENT_ID);
        when(events.getEvent(EVENT_ID)).thenThrow(new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE));
        assertStatus(HttpStatus.SERVICE_UNAVAILABLE, () -> service.acceptProposal("proposal", "organizer"));
        verify(proposals, never()).save(any());
        verify(requests, never()).save(any());
        verifyNoInteractions(bookings);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void acceptedProposalUsesRealEventAndProposalMoney(boolean storedDeposit) {
        ServiceProposal proposal = proposal(EVENT_ID);
        proposal.setDepositAmount(storedDeposit ? 900_000L : null);
        when(events.getEvent(EVENT_ID)).thenReturn(event);
        if (!storedDeposit) {
            when(packages.findById("package")).thenReturn(Optional.of(ServicePackage.builder()
                    .price(10_000_000L).depositRate(25).build()));
        }
        when(proposals.save(proposal)).thenReturn(proposal);
        when(proposals.findByRequestIdOrderByCreatedAtDesc("request")).thenReturn(List.of(proposal));
        service.acceptProposal("proposal", "organizer");
        var captor = ArgumentCaptor.forClass(ServiceBooking.class);
        verify(bookings).save(captor.capture());
        assertRealEvent(captor.getValue());
        assertEquals(8_000_000L, captor.getValue().getQuotedPrice());
        assertEquals(storedDeposit ? 900_000L : 2_000_000L, captor.getValue().getDepositAmount());
        assertEquals("ACCEPTED", proposal.getStatus());
        verify(requests).save(argThat(request -> "FULFILLED".equals(request.getStatus())));
    }

    private ServiceProposal proposal(String eventId) {
        var proposal = ServiceProposal.builder().id("proposal").requestId("request").serviceId("package")
                .vendorId("vendor").proposedPrice(8_000_000L).depositAmount(900_000L).build();
        var request = ServiceRequest.builder().id("request").organizerId("organizer").eventId(eventId)
                .eventName("Fake").eventDate("Fake").eventLocation("Fake").title("Dịch vụ").build();
        when(proposals.findById("proposal")).thenReturn(Optional.of(proposal));
        when(requests.findById("request")).thenReturn(Optional.of(request));
        return proposal;
    }

    private ServiceBooking create(String eventId) {
        var request = CreateBookingRequest.builder().serviceId("package").eventId(eventId)
                .eventName("Fake").eventDate("Fake").eventLocation("Fake")
                .quotedPrice(1000L).depositAmount(1L).build();
        return service.createBooking(request, "organizer", "Organizer", "email", "phone");
    }

    private void assertRealEvent(ServiceBooking booking) {
        assertEquals(EVENT_ID, booking.getEventId());
        assertEquals(event.title(), booking.getEventName());
        assertEquals(event.startDate().toString(), booking.getEventDate());
        assertEquals("Hội trường, 123 Đường A, Hà Nội", booking.getEventLocation());
        assertEquals(event.startDate(), booking.getEventStartAt());
        assertEquals(event.endDate(), booking.getEventEndAt());
    }

    private void assertStatus(HttpStatus status, Runnable action) {
        assertEquals(status, assertThrows(ResponseStatusException.class, action::run).getStatusCode());
    }
}
