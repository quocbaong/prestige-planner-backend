package com.prestigeplanner.event.service;

import com.prestigeplanner.event.dto.request.ChecklistItemRequest;
import com.prestigeplanner.event.dto.response.ChecklistItemResponse;
import com.prestigeplanner.event.support.IdempotencyGuard;

import java.util.List;
import java.util.UUID;

public interface ChecklistItemService {
    List<ChecklistItemResponse> findOwned(UUID eventId, UUID owner);

    IdempotencyGuard.Result<ChecklistItemResponse> create(
            UUID eventId, UUID owner, ChecklistItemRequest.Create request, String key);

    ChecklistItemResponse update(UUID eventId, UUID id, UUID owner, ChecklistItemRequest request);

    void delete(UUID eventId, UUID id, UUID owner);
}
