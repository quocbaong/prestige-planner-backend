package com.prestigeplanner.event.service.impl;

import com.prestigeplanner.event.dto.request.ChecklistItemRequest;
import com.prestigeplanner.event.dto.response.ChecklistItemResponse;
import com.prestigeplanner.event.entity.EventChecklistItem;
import com.prestigeplanner.event.repository.ChecklistItemRepository;
import com.prestigeplanner.event.repository.EventRepository;
import com.prestigeplanner.event.service.ChecklistItemService;
import com.prestigeplanner.event.support.IdempotencyGuard;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static com.prestigeplanner.event.support.EventExceptions.bad;
import static com.prestigeplanner.event.support.EventExceptions.notFound;

@Service
@RequiredArgsConstructor
public class ChecklistItemServiceImpl implements ChecklistItemService {
    private final ChecklistItemRepository items;
    private final EventRepository events;
    private final IdempotencyGuard idempotency;

    @Override
    public List<ChecklistItemResponse> findOwned(UUID eventId, UUID owner) {
        ensureOwner(eventId, owner);
        return items.findByEventIdOrderBySortOrderAscCreatedAtAsc(eventId).stream()
                .map(ChecklistItemServiceImpl::response)
                .toList();
    }

    @Override
    public IdempotencyGuard.Result<ChecklistItemResponse> create(
            UUID eventId, UUID owner, ChecklistItemRequest.Create request, String key) {
        ensureOwner(eventId, owner);
        validateTitle(request.title());

        // Keys are actor-scoped. Bind the request to its parent event as well as its body.
        return idempotency.create(owner, "checklist.create", key, List.of(eventId, request),
                () -> {
                    ensureOwner(eventId, owner);
                    Instant now = Instant.now();
                    return response(items.save(EventChecklistItem.builder()
                            .id(UUID.randomUUID())
                            .eventId(eventId)
                            .title(request.title())
                            .note(request.note())
                            .dueDate(request.dueDate())
                            .sortOrder(request.sortOrder() == null ? 0 : request.sortOrder())
                            .createdAt(now)
                            .updatedAt(now)
                            .build()));
                },
                ChecklistItemResponse::id,
                id -> {
                    ensureOwner(eventId, owner);
                    return response(items.findByIdAndEventId(id, eventId)
                            .orElseThrow(() -> notFound("Checklist item", id)));
                });
    }

    @Override
    @Transactional
    public ChecklistItemResponse update(UUID eventId, UUID id, UUID owner, ChecklistItemRequest request) {
        ensureOwner(eventId, owner);
        if (request.title() != null) validateTitle(request.title());

        EventChecklistItem item = items.findForUpdateByIdAndEventId(id, eventId)
                .orElseThrow(() -> notFound("Checklist item", id));
        if (request.title() != null) item.setTitle(request.title());
        if (request.note() != null) item.setNote(request.note());
        if (request.dueDate() != null) item.setDueDate(request.dueDate());
        if (request.completed() != null) item.setCompleted(request.completed());
        if (request.sortOrder() != null) item.setSortOrder(request.sortOrder());
        item.setUpdatedAt(Instant.now());
        return response(item);
    }

    @Override
    @Transactional
    public void delete(UUID eventId, UUID id, UUID owner) {
        ensureOwner(eventId, owner);
        items.delete(items.findForUpdateByIdAndEventId(id, eventId)
                .orElseThrow(() -> notFound("Checklist item", id)));
    }

    private void ensureOwner(UUID eventId, UUID owner) {
        if (events.findByIdAndOrganizerId(eventId, owner).isEmpty()) throw notFound(eventId);
    }

    private static void validateTitle(String title) {
        if (title == null || title.isBlank() || title.codePointCount(0, title.length()) > 300) {
            throw bad("Checklist item title must contain 1 to 300 characters and must not be blank");
        }
    }

    private static ChecklistItemResponse response(EventChecklistItem item) {
        return new ChecklistItemResponse(item.getId(), item.getEventId(), item.getTitle(),
                item.getNote(), item.getDueDate(), item.isCompleted(), item.getSortOrder(),
                item.getCreatedAt(), item.getUpdatedAt());
    }
}
