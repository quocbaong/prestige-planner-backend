package com.prestigeplanner.event.service;

import com.prestigeplanner.event.dto.request.TimelineRequest;
import com.prestigeplanner.event.dto.response.TimelineResponse;
import com.prestigeplanner.event.support.IdempotencyGuard;

import java.util.*;

public interface TimelineService {
    List<TimelineResponse> findOwned(UUID eventId, UUID owner);

    TimelineResponse create(UUID eventId, UUID owner, TimelineRequest r);

    IdempotencyGuard.Result<TimelineResponse> create(UUID eventId, UUID owner, TimelineRequest r, String key);

    TimelineResponse update(UUID eventId, UUID id, UUID owner, TimelineRequest r);

    void delete(UUID eventId, UUID id, UUID owner);
}
