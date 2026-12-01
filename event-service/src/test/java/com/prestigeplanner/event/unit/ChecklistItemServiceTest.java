package com.prestigeplanner.event.unit;

import com.prestigeplanner.event.dto.request.ChecklistItemRequest;
import com.prestigeplanner.event.dto.response.ChecklistItemResponse;
import com.prestigeplanner.event.entity.Event;
import com.prestigeplanner.event.entity.EventChecklistItem;
import com.prestigeplanner.event.repository.ChecklistItemRepository;
import com.prestigeplanner.event.repository.EventRepository;
import com.prestigeplanner.event.service.impl.ChecklistItemServiceImpl;
import com.prestigeplanner.event.support.IdempotencyGuard;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ChecklistItemServiceTest {
    private final UUID owner = UUID.randomUUID();
    private final UUID eventId = UUID.randomUUID();
    private final UUID itemId = UUID.randomUUID();
    private final ChecklistItemRepository items = mock(ChecklistItemRepository.class);
    private final EventRepository events = mock(EventRepository.class);
    private final IdempotencyGuard guard = mock(IdempotencyGuard.class);
    private final ChecklistItemServiceImpl service = new ChecklistItemServiceImpl(items, events, guard);

    @Test
    void listsItemsInRepositoryOrder() {
        allowOwner();
        var first = EventChecklistItem.builder().id(itemId).eventId(eventId).title("First").build();
        var second = EventChecklistItem.builder().id(UUID.randomUUID()).eventId(eventId).title("Second").build();
        when(items.findByEventIdOrderBySortOrderAscCreatedAtAsc(eventId)).thenReturn(List.of(first, second));

        assertEquals(List.of("First", "Second"), service.findOwned(eventId, owner).stream()
                .map(ChecklistItemResponse::title)
                .toList());
    }

    @Test
    void updatesSuppliedFieldsAndLeavesNullFieldsUnchanged() {
        allowOwner();
        Instant due = Instant.parse("2027-01-01T10:00:00Z");
        Instant created = Instant.parse("2026-11-29T10:00:00Z");
        var item = EventChecklistItem.builder().id(itemId).eventId(eventId).title("Book venue")
                .note("Main hall").dueDate(due).completed(true).sortOrder(5)
                .createdAt(created).updatedAt(created).build();
        when(items.findForUpdateByIdAndEventId(itemId, eventId)).thenReturn(Optional.of(item));

        var updated = service.update(eventId, itemId, owner,
                new ChecklistItemRequest("Confirm venue", null, null, false, 0));
        assertEquals("Confirm venue", updated.title());
        assertEquals("Main hall", updated.note());
        assertEquals(due, updated.dueDate());
        assertFalse(updated.completed());
        assertEquals(0, updated.sortOrder());
        assertEquals(created, updated.createdAt());
        assertTrue(updated.updatedAt().isAfter(created));

        service.delete(eventId, itemId, owner);
        verify(items).delete(item);
    }

    @Test
    void rejectsNonOwnerForAllOperationsWithoutReadingItemsOrKeys() {
        var request = new ChecklistItemRequest.Create("Book venue", null, null, null);
        var update = new ChecklistItemRequest(null, null, null, true, null);
        var listError = assertThrows(ResponseStatusException.class, () -> service.findOwned(eventId, owner));
        var createError = assertThrows(ResponseStatusException.class,
                () -> service.create(eventId, owner, request, "checklist:1"));
        var updateError = assertThrows(ResponseStatusException.class,
                () -> service.update(eventId, itemId, owner, update));
        var deleteError = assertThrows(ResponseStatusException.class, () -> service.delete(eventId, itemId, owner));
        for (var error : List.of(listError, createError, updateError, deleteError)) {
            assertEquals(HttpStatus.NOT_FOUND, error.getStatusCode());
            assertEquals("Event not found with id: " + eventId, error.getReason());
        }
        verifyNoInteractions(items, guard);
    }

    @Test
    void rejectsUpdatesAndDeletesForItemsOutsideTheOwnedEvent() {
        allowOwner();
        var update = new ChecklistItemRequest(null, null, null, true, null);
        assertEquals(HttpStatus.NOT_FOUND, assertThrows(ResponseStatusException.class,
                () -> service.update(eventId, itemId, owner, update)).getStatusCode());
        assertEquals(HttpStatus.NOT_FOUND, assertThrows(ResponseStatusException.class,
                () -> service.delete(eventId, itemId, owner)).getStatusCode());
        verify(items, times(2)).findForUpdateByIdAndEventId(itemId, eventId);
        verifyNoMoreInteractions(items);
    }

    private void allowOwner() {
        when(events.findByIdAndOrganizerId(eventId, owner)).thenReturn(Optional.of(new Event()));
    }
}
