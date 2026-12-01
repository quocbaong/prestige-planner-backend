package com.prestigeplanner.event.unit;

import com.prestigeplanner.event.client.TicketCatalogPort;
import com.prestigeplanner.event.controller.OrganizerEventController;
import com.prestigeplanner.event.dto.request.UpdateEventRequest;
import com.prestigeplanner.event.entity.Event;
import com.prestigeplanner.event.repository.EventOnlineConfigRepository;
import com.prestigeplanner.event.repository.EventRepository;
import com.prestigeplanner.event.service.impl.EventManagementServiceImpl;
import com.prestigeplanner.event.support.EventOutboxWriter;
import com.prestigeplanner.event.support.EventResponseMapper;
import com.prestigeplanner.event.support.EventVersionConflictAdvice;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static com.prestigeplanner.event.unit.EventCreateIdempotencyTest.organizer;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class EventVersionConflictTest {
    private static final String EVENTS = "/api/v1/organizer/events";
    private final UUID owner = UUID.randomUUID();
    private final UUID eventId = UUID.randomUUID();
    private final Event event = Event.builder().id(eventId).organizerId(owner).title("Original")
            .startDate(Instant.parse("2027-01-01T10:00:00Z"))
            .endDate(Instant.parse("2027-01-01T12:00:00Z"))
            .version(7L).build();
    private final EventRepository events = mock(EventRepository.class);
    private final EventOnlineConfigRepository onlineConfigs = mock(EventOnlineConfigRepository.class);
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        var ticketCatalog = mock(TicketCatalogPort.class);
        var mapper = new EventResponseMapper(events, ticketCatalog, onlineConfigs);
        var service = new EventManagementServiceImpl(
                events, ticketCatalog, mapper, mock(EventOutboxWriter.class), onlineConfigs, null);
        mvc = MockMvcBuilders.standaloneSetup(new OrganizerEventController(service))
                .setControllerAdvice(new EventVersionConflictAdvice()).build();
        when(events.byOwner(eventId, owner)).thenReturn(Optional.of(event));
    }

    @Test
    void organizerGetReturnsStoredVersion() throws Exception {
        mvc.perform(get(EVENTS + "/{id}", eventId).principal(organizer(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(7));
    }

    @Test
    void createReturnsInitialVersion() throws Exception {
        when(events.insertEvent(eq(owner), any(), eq("conference"))).thenReturn(eventId);
        when(events.byId(eventId)).thenReturn(Optional.of(Event.builder().id(eventId).build()));

        mvc.perform(post(EVENTS).principal(organizer(owner)).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"title":"Conference","description":"Sessions","venue":"Hall",
                                 "address":"Main Street","city":"Hanoi",
                                 "startDate":"2027-01-01T10:00:00Z","endDate":"2027-01-01T12:00:00Z"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.version").value(0));
    }

    @Test
    void matchingVersionSavesAndReturnsNextVersion() throws Exception {
        assertSuccessfulUpdate("""
                {"title":"Renamed","expectedVersion":7}
                """, 7L);
    }

    @Test
    void omittedVersionStillSavesAndAdvancesVersion() throws Exception {
        assertSuccessfulUpdate("""
                {"title":"Renamed"}
                """, null);
    }

    @Test
    void knownStaleVersionReturnsConflictWithoutAttemptingAnUpdate() throws Exception {
        putEvent("""
                {"title":"Renamed","expectedVersion":6}
                """).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));

        verify(events).byOwner(eventId, owner);
        verifyNoMoreInteractions(events);
        verifyNoInteractions(onlineConfigs);
    }

    @Test
    void zeroRowsAfterMatchingReadReturnsConflictWithoutSavingOnlineConfig() throws Exception {
        when(events.updateEvent(eq(eventId), any(UpdateEventRequest.class), eq("renamed"))).thenReturn(0);

        putEvent("""
                {"title":"Renamed","expectedVersion":7,"onlineConfig":{"meetingUrl":"https://example.com"}}
                """).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("VERSION_CONFLICT"))
                .andExpect(jsonPath("$.correlationId").value("test-event-edit"))
                .andExpect(jsonPath("$.details").isEmpty());

        verify(events).byOwner(eventId, owner);
        verify(events).updateEvent(eq(eventId), any(UpdateEventRequest.class), eq("renamed"));
        verifyNoMoreInteractions(events);
        verifyNoInteractions(onlineConfigs);
    }

    private void assertSuccessfulUpdate(String body, Long expectedVersion) throws Exception {
        var saved = Event.builder().id(eventId).organizerId(owner).title("Renamed").version(8L).build();
        when(events.byOwner(eventId, owner)).thenReturn(Optional.of(event), Optional.of(saved));
        when(events.updateEvent(eq(eventId), any(UpdateEventRequest.class), eq("renamed"))).thenReturn(1);

        putEvent(body).andExpect(status().isOk())
                .andExpect(jsonPath("$.title").value("Renamed"))
                .andExpect(jsonPath("$.version").value(8));

        var request = ArgumentCaptor.forClass(UpdateEventRequest.class);
        verify(events).updateEvent(eq(eventId), request.capture(), eq("renamed"));
        assertThat(request.getValue().getExpectedVersion()).isEqualTo(expectedVersion);
    }

    private ResultActions putEvent(String body) throws Exception {
        return mvc.perform(put(EVENTS + "/{id}", eventId).principal(organizer(owner))
                .header("X-Correlation-Id", "test-event-edit")
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }
}
