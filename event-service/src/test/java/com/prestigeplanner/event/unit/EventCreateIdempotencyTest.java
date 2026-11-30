package com.prestigeplanner.event.unit;

import com.prestigeplanner.event.controller.OrganizerEventController;
import com.prestigeplanner.event.dto.response.EventResponse;
import com.prestigeplanner.event.entity.Event;
import com.prestigeplanner.event.repository.EventIdempotencyRepository;
import com.prestigeplanner.event.repository.EventRepository;
import com.prestigeplanner.event.service.impl.EventManagementServiceImpl;
import com.prestigeplanner.event.support.EventOutboxWriter;
import com.prestigeplanner.event.support.EventResponseMapper;
import com.prestigeplanner.event.support.IdempotencyConflictAdvice;
import com.prestigeplanner.event.support.IdempotencyGuard;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.BeanUtils;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.HashMap;
import java.util.Optional;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class EventCreateIdempotencyTest {
    private static final String BODY = """
            {"title":"Conference","description":"Sessions","venue":"Hall","address":"Main Street",
             "city":"Hanoi","startDate":"2027-01-01T10:00:00Z","endDate":"2027-01-01T12:00:00Z"}
            """;
    private final UUID owner = UUID.randomUUID();
    private final UUID eventId = UUID.randomUUID();
    private final Event event = Event.builder().id(eventId).title("Conference").build();
    private final EventRepository events = mock(EventRepository.class);
    private final EventOutboxWriter outbox = mock(EventOutboxWriter.class);
    private final EventIdempotencyRepository keys = mock(EventIdempotencyRepository.class);
    private MockMvc mvc;

    @BeforeEach
    void setUp() throws Exception {
        var mapper = mock(EventResponseMapper.class);
        var service = new EventManagementServiceImpl(
                events, null, mapper, outbox, null, guard(keys));
        mvc = mvc(new OrganizerEventController(service));

        when(events.insertEvent(eq(owner), any(), eq("conference"))).thenReturn(eventId);
        when(events.byId(eventId)).thenReturn(Optional.of(event));
        when(events.byOwner(eventId, owner)).thenReturn(Optional.of(event));
        when(mapper.response(any(Event.class))).thenAnswer(invocation -> {
            Event stored = invocation.getArgument(0);
            var response = new EventResponse();
            response.setId(stored.getId());
            response.setTitle(stored.getTitle());
            return response;
        });
    }

    @Test
    void replaysNormalizedBodyAndReadsCurrentEvent() throws Exception {
        postEvent(BODY, "draft:1").andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(eventId.toString()));
        event.setTitle("Renamed");
        postEvent("""
                {"city":"Hanoi","venue":"Hall","title":"Conference","address":"Main Street",
                 "endDate":"2027-01-01T12:00:00Z","description":"Sessions",
                 "startDate":"2027-01-01T17:00:00+07:00"}
                """, "draft:1").andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(eventId.toString()))
                .andExpect(jsonPath("$.title").value("Renamed"));

        verify(events).insertEvent(eq(owner), any(), eq("conference"));
        verify(outbox).write(eq("EventCreated"), eq(eventId), any());
        verify(events).byOwner(eventId, owner);
    }

    @Test
    void rejectsDifferentBodyForClaimedKey() throws Exception {
        postEvent(BODY, "draft:1").andExpect(status().isCreated());
        postEvent(BODY.replace("Sessions", "New content"), "draft:1")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_CONFLICT"));
        verify(events, times(1)).insertEvent(eq(owner), any(), anyString());
        verify(keys, times(1)).complete(eq(owner), eq("event.create"), eq("draft:1"), eq(eventId));
    }

    @Test
    void rejectsReplayAfterOwnershipLoss() throws Exception {
        postEvent(BODY, "draft:1").andExpect(status().isCreated());
        when(events.byOwner(eventId, owner)).thenReturn(Optional.empty());
        postEvent(BODY, "draft:1").andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("EVENT_NOT_FOUND"));
        verify(events).insertEvent(eq(owner), any(), anyString());
    }

    @Test
    void noHeaderUsesExistingCreatePath() throws Exception {
        postEvent(BODY, null).andExpect(status().isCreated());
        postEvent(BODY, null).andExpect(status().isCreated());
        verify(events, times(2)).insertEvent(eq(owner), any(), anyString());
        verifyNoInteractions(keys);
    }

    @Test
    void invalidKeysAreRejectedBeforeAnyWrite() throws Exception {
        for (String key : new String[] {"", "space here", "a".repeat(65)}) {
            postEvent(BODY, key).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("EVENT_INVALID_REQUEST"));
        }
        verifyNoInteractions(events, keys, outbox);
    }

    private ResultActions postEvent(String body, String key) throws Exception {
        var request = post("/api/v1/organizer/events").principal(organizer(owner))
                .contentType(MediaType.APPLICATION_JSON).content(body);
        if (key != null) request.header(IdempotencyGuard.HEADER, key);
        return mvc.perform(request);
    }

    static JwtAuthenticationToken organizer(UUID actor) {
        return new JwtAuthenticationToken(Jwt.withTokenValue("test")
                .header("alg", "none").subject(actor.toString()).build());
    }

    static MockMvc mvc(Object... controllers) throws ClassNotFoundException {
        var existingAdvice = BeanUtils.instantiateClass(
                Class.forName("com.prestigeplanner.event.exception.EventExceptionHandler"));
        return MockMvcBuilders.standaloneSetup(controllers)
                .setControllerAdvice(new IdempotencyConflictAdvice(), existingAdvice).build();
    }

    static IdempotencyGuard guard(EventIdempotencyRepository keys) {
        record Scope(UUID actor, String operation, String key) {}
        var entries = new HashMap<Scope, EventIdempotencyRepository.Entry>();
        when(keys.claim(any(), anyString(), anyString(), anyString())).thenAnswer(invocation ->
                entries.putIfAbsent(new Scope(invocation.getArgument(0), invocation.getArgument(1),
                        invocation.getArgument(2)), new EventIdempotencyRepository.Entry(
                        invocation.getArgument(3), null)) == null);
        when(keys.get(any(), anyString(), anyString())).thenAnswer(invocation ->
                entries.get(new Scope(invocation.getArgument(0), invocation.getArgument(1),
                        invocation.getArgument(2))));
        doAnswer(invocation -> {
            var scope = new Scope(invocation.getArgument(0), invocation.getArgument(1),
                    invocation.getArgument(2));
            entries.computeIfPresent(scope, (ignored, entry) ->
                    new EventIdempotencyRepository.Entry(entry.requestHash(), invocation.getArgument(3)));
            return null;
        }).when(keys).complete(any(), anyString(), anyString(), any());
        return new IdempotencyGuard(keys, Jackson2ObjectMapperBuilder.json().build());
    }
}
