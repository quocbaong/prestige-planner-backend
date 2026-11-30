package com.prestigeplanner.event.unit;

import com.prestigeplanner.event.controller.ChecklistItemController;
import com.prestigeplanner.event.entity.Event;
import com.prestigeplanner.event.entity.EventChecklistItem;
import com.prestigeplanner.event.repository.ChecklistItemRepository;
import com.prestigeplanner.event.repository.EventIdempotencyRepository;
import com.prestigeplanner.event.repository.EventRepository;
import com.prestigeplanner.event.service.impl.ChecklistItemServiceImpl;
import com.prestigeplanner.event.support.IdempotencyGuard;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static com.prestigeplanner.event.unit.EventCreateIdempotencyTest.guard;
import static com.prestigeplanner.event.unit.EventCreateIdempotencyTest.mvc;
import static com.prestigeplanner.event.unit.EventCreateIdempotencyTest.organizer;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class ChecklistItemControllerTest {
    private static final String BODY = """
            {"title":"Book venue","note":"Logistics","dueDate":"2027-01-01T10:00:00Z","sortOrder":3}
            """;
    private final UUID owner = UUID.randomUUID();
    private final UUID event = UUID.randomUUID();
    private final String path = "/api/v1/organizer/events/" + event + "/checklist-items";
    private final EventRepository events = mock(EventRepository.class);
    private final ChecklistItemRepository items = mock(ChecklistItemRepository.class);
    private final EventIdempotencyRepository keys = mock(EventIdempotencyRepository.class);
    private MockMvc mvc;
    private EventChecklistItem stored;

    @BeforeEach
    void setUp() throws Exception {
        mvc = mvc(new ChecklistItemController(new ChecklistItemServiceImpl(items, events, guard(keys))));
        when(events.findByIdAndOrganizerId(event, owner)).thenReturn(Optional.of(new Event()));
        when(items.save(any(EventChecklistItem.class))).thenAnswer(invocation -> {
            stored = invocation.getArgument(0);
            return stored;
        });
    }

    @Test
    void sameKeyReplaysTheItemAndDifferentBodyOrEventConflicts() throws Exception {
        create(owner, "checklist:1", BODY).andExpect(status().isCreated())
                .andExpect(jsonPath("$.eventId").value(event.toString()))
                .andExpect(jsonPath("$.note").value("Logistics"))
                .andExpect(jsonPath("$.dueDate").isNotEmpty())
                .andExpect(jsonPath("$.completed").value(false))
                .andExpect(jsonPath("$.sortOrder").value(3));
        when(items.findByIdAndEventId(stored.getId(), event)).thenReturn(Optional.of(stored));

        create(owner, "checklist:1", BODY).andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(stored.getId().toString()));
        create(owner, "checklist:1", BODY.replace("Logistics", "Venue")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_CONFLICT"));

        UUID otherEvent = UUID.randomUUID();
        when(events.findByIdAndOrganizerId(otherEvent, owner)).thenReturn(Optional.of(new Event()));
        mvc.perform(post("/api/v1/organizer/events/{eventId}/checklist-items", otherEvent)
                        .principal(organizer(owner)).contentType(MediaType.APPLICATION_JSON).content(BODY)
                        .header(IdempotencyGuard.HEADER, "checklist:1"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_CONFLICT"));

        verify(items).save(any(EventChecklistItem.class));
        verify(keys).complete(owner, "checklist.create", "checklist:1", stored.getId());
    }

    @Test
    void replayRechecksOwnershipAndAnotherOrganizerCannotCreate() throws Exception {
        create(owner, "checklist:1", BODY).andExpect(status().isCreated());
        create(UUID.randomUUID(), "checklist:1", BODY).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("EVENT_NOT_FOUND"));
        // Access is lost while the idempotency claim is being checked.
        when(events.findByIdAndOrganizerId(event, owner)).thenReturn(Optional.of(new Event()), Optional.empty());
        create(owner, "checklist:1", BODY).andExpect(status().isNotFound());
        verify(items).save(any(EventChecklistItem.class));
        verifyNoMoreInteractions(items);
    }

    @Test
    void validatesTitleAndRequiresAValidKey() throws Exception {
        String titleOnly = "{\"title\":\"Book venue\"}";
        create(owner, "checklist:1", "{}").andExpect(status().isBadRequest());
        create(owner, "checklist:1", "{\"title\":\"   \"}").andExpect(status().isBadRequest());
        create(owner, "checklist:1", "{\"title\":\"" + "a".repeat(301) + "\"}")
                .andExpect(status().isBadRequest());
        create(owner, null, titleOnly).andExpect(status().isBadRequest());
        create(owner, "has space", titleOnly).andExpect(status().isBadRequest());
        verifyNoInteractions(items, keys);
    }

    @Test
    void ownerCanListToggleAndDelete() throws Exception {
        create(owner, "checklist:1", "{\"title\":\"" + "a".repeat(300) + "\"}")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.completed").value(false))
                .andExpect(jsonPath("$.sortOrder").value(0));
        UUID id = stored.getId();
        when(items.findByEventIdOrderBySortOrderAscCreatedAtAsc(event)).thenReturn(List.of(stored));
        when(items.findForUpdateByIdAndEventId(id, event)).thenReturn(Optional.of(stored));

        mvc.perform(get(path).principal(organizer(owner))).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(id.toString()));
        mvc.perform(put(path + "/" + id).principal(organizer(owner))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"completed\":true,\"title\":null}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.completed").value(true))
                .andExpect(jsonPath("$.title").value("a".repeat(300)));
        mvc.perform(put(path + "/" + id).principal(organizer(owner))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"title\":\" \"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(delete(path + "/" + id).principal(organizer(owner)))
                .andExpect(status().isNoContent()).andExpect(content().string(""));
        verify(items).delete(stored);
    }

    private ResultActions create(UUID actor, String key, String body) throws Exception {
        var request = post(path).principal(organizer(actor)).contentType(MediaType.APPLICATION_JSON).content(body);
        if (key != null) request.header(IdempotencyGuard.HEADER, key);
        return mvc.perform(request);
    }
}
