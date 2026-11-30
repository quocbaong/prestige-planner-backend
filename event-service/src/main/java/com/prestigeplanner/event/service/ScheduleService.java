package com.prestigeplanner.event.service;

import com.prestigeplanner.event.dto.request.ScheduleRequest;
import com.prestigeplanner.event.dto.response.ScheduleResponse;
import com.prestigeplanner.event.support.IdempotencyGuard;

import java.util.*;

public interface ScheduleService {
    List<ScheduleResponse> findOwned(UUID eventId, UUID owner);

    ScheduleResponse create(UUID eventId, UUID owner, ScheduleRequest r);

    IdempotencyGuard.Result<ScheduleResponse> create(UUID eventId, UUID owner, ScheduleRequest r, String key);

    ScheduleResponse update(UUID eventId, UUID id, UUID owner, ScheduleRequest r);

    void delete(UUID eventId, UUID id, UUID owner);
}
