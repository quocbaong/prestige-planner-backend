package com.prestigeplanner.event.service;

import com.prestigeplanner.event.dto.request.TimelineRequest;
import com.prestigeplanner.event.dto.response.TimelineResponse;

import java.util.*;

public interface TimelineService {
    List<TimelineResponse> findOwned(UUID eventId, UUID owner);

    TimelineResponse create(UUID eventId, UUID owner, TimelineRequest r);

    TimelineResponse update(UUID eventId, UUID id, UUID owner, TimelineRequest r);

    void delete(UUID eventId, UUID id, UUID owner);
}
