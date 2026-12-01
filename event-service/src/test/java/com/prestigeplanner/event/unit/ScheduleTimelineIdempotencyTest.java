package com.prestigeplanner.event.unit;

import com.prestigeplanner.event.controller.ScheduleController;
import com.prestigeplanner.event.controller.TimelineController;
import com.prestigeplanner.event.entity.Event;
import com.prestigeplanner.event.entity.EventSchedule;
import com.prestigeplanner.event.entity.EventTimeline;
import com.prestigeplanner.event.repository.EventIdempotencyRepository;
import com.prestigeplanner.event.repository.EventRepository;
import com.prestigeplanner.event.repository.ScheduleRepository;
import com.prestigeplanner.event.repository.TimelineRepository;
import com.prestigeplanner.event.service.impl.ScheduleServiceImpl;
import com.prestigeplanner.event.service.impl.TimelineServiceImpl;
import com.prestigeplanner.event.support.IdempotencyGuard;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.util.HashMap;
import java.util.Optional;
import java.util.UUID;

import static com.prestigeplanner.event.unit.EventCreateIdempotencyTest.guard;
import static com.prestigeplanner.event.unit.EventCreateIdempotencyTest.mvc;
import static com.prestigeplanner.event.unit.EventCreateIdempotencyTest.organizer;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class ScheduleTimelineIdempotencyTest {
    private static final String SCHEDULE = """
            {"title":"Opening","startTime":"2027-01-01T10:00:00Z","endTime":"2027-01-01T11:00:00Z"}
            """;
    private static final String TIMELINE = """
            {"title":"Opening","dueDate":"2027-01-01T11:00:00Z"}
            """;
    private final UUID owner = UUID.randomUUID();
    private final UUID eventId = UUID.randomUUID();
    private final EventRepository events = mock(EventRepository.class);
    private final ScheduleRepository schedules = mock(ScheduleRepository.class);
    private final TimelineRepository timelines = mock(TimelineRepository.class);
    private final EventIdempotencyRepository keys = mock(EventIdempotencyRepository.class);
    private MockMvc mvc;

    @BeforeEach
    void setUp() throws Exception {
        var guard = guard(keys);
        mvc = mvc(new ScheduleController(new ScheduleServiceImpl(schedules, events, guard)),
                new TimelineController(new TimelineServiceImpl(timelines, events, guard)));
        when(events.findByIdAndOrganizerId(eventId, owner)).thenReturn(Optional.of(new Event()));

        var storedSchedules = new HashMap<UUID, EventSchedule>();
        when(schedules.save(any(EventSchedule.class))).thenAnswer(invocation -> {
            EventSchedule item = invocation.getArgument(0);
            storedSchedules.put(item.getId(), item);
            return item;
        });
        when(schedules.findByIdAndEventId(any(), any())).thenAnswer(invocation ->
                Optional.ofNullable(storedSchedules.get(invocation.getArgument(0)))
                        .filter(item -> item.getEventId().equals(invocation.getArgument(1))));

        var storedTimelines = new HashMap<UUID, EventTimeline>();
        when(timelines.save(any(EventTimeline.class))).thenAnswer(invocation -> {
            EventTimeline item = invocation.getArgument(0);
            storedTimelines.put(item.getId(), item);
            return item;
        });
        when(timelines.findByIdAndEventId(any(), any())).thenAnswer(invocation ->
                Optional.ofNullable(storedTimelines.get(invocation.getArgument(0)))
                        .filter(item -> item.getEventId().equals(invocation.getArgument(1))));
    }

    @ParameterizedTest
    @ValueSource(strings = {"schedules", "timelines"})
    void replayReturnsOriginalIdAndDifferentBodyConflicts(String path) throws Exception {
        ResultActions created = create(path, eventId, owner, "item:1", body(path))
                .andExpect(status().isCreated());
        if (path.equals("timelines")) {
            created.andExpect(jsonPath("$.status").value("PENDING"))
                    .andExpect(jsonPath("$.progress").value(0));
        }
        create(path, eventId, owner, "item:1", body(path)).andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id(created)));
        create(path, eventId, owner, "item:1", body(path).replace("Opening", "Closing"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_CONFLICT"));
        verifyWrites(path, 1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"schedules", "timelines"})
    void forbidsReplayForAnotherOrganizerAndAfterOwnershipLoss(String path) throws Exception {
        create(path, eventId, owner, "item:1", body(path)).andExpect(status().isCreated());
        create(path, eventId, UUID.randomUUID(), "item:1", body(path))
                .andExpect(status().isNotFound());
        when(events.findByIdAndOrganizerId(eventId, owner))
                .thenReturn(Optional.of(new Event()), Optional.empty());
        create(path, eventId, owner, "item:1", body(path)).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("EVENT_NOT_FOUND"));
        verifyWrites(path, 1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"schedules", "timelines"})
    void noHeaderCreatesAsBefore(String path) throws Exception {
        var first = create(path, eventId, owner, null, body(path)).andExpect(status().isCreated());
        var second = create(path, eventId, owner, null, body(path)).andExpect(status().isCreated());
        assertNotEquals(id(first), id(second));
        verifyWrites(path, 2);
        verifyNoInteractions(keys);
    }

    @Test
    void scheduleKeyIsScopedToItsEvent() throws Exception {
        UUID otherEvent = UUID.randomUUID();
        when(events.findByIdAndOrganizerId(otherEvent, owner)).thenReturn(Optional.of(new Event()));
        var first = create("schedules", eventId, owner, "item:1", SCHEDULE)
                .andExpect(status().isCreated());
        var second = create("schedules", otherEvent, owner, "item:1", SCHEDULE)
                .andExpect(status().isCreated());
        assertNotEquals(id(first), id(second));
        create("schedules", otherEvent, owner, "item:1", SCHEDULE)
                .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(id(second)));
        verify(schedules, times(2)).save(any(EventSchedule.class));
    }

    @Test
    void timelineKeyCannotReturnAnItemForADifferentEvent() throws Exception {
        UUID otherEvent = UUID.randomUUID();
        when(events.findByIdAndOrganizerId(otherEvent, owner)).thenReturn(Optional.of(new Event()));
        create("timelines", eventId, owner, "item:1", TIMELINE).andExpect(status().isCreated());
        create("timelines", otherEvent, owner, "item:1", TIMELINE).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_CONFLICT"));
        verify(timelines).save(any(EventTimeline.class));
    }

    private ResultActions create(String path, UUID event, UUID actor, String key, String body) throws Exception {
        var request = post("/api/v1/organizer/events/{eventId}/{items}", event, path)
                .principal(organizer(actor)).contentType(MediaType.APPLICATION_JSON).content(body);
        if (key != null) request.header(IdempotencyGuard.HEADER, key);
        return mvc.perform(request);
    }

    private static String body(String path) {
        return path.equals("schedules") ? SCHEDULE : TIMELINE;
    }

    private static String id(ResultActions result) throws Exception {
        return com.jayway.jsonpath.JsonPath.read(
                result.andReturn().getResponse().getContentAsString(), "$.id");
    }

    private void verifyWrites(String path, int count) {
        if (path.equals("schedules")) verify(schedules, times(count)).save(any(EventSchedule.class));
        else verify(timelines, times(count)).save(any(EventTimeline.class));
    }
}
