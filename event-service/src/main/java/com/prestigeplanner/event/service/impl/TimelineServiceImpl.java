package com.prestigeplanner.event.service.impl;

import com.prestigeplanner.event.dto.request.TimelineRequest;
import com.prestigeplanner.event.dto.response.TimelineResponse;
import com.prestigeplanner.event.service.*;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;

import java.util.*;

@Service
@RequiredArgsConstructor
public class TimelineServiceImpl implements TimelineService {
    private final EventApplicationService events;

    @Override
    public List<TimelineResponse> findOwned(UUID eventId, UUID owner) {
        return events.organizerTimelines(eventId, owner);
    }

    @Override
    public TimelineResponse create(UUID eventId, UUID owner, TimelineRequest r) {
        return events.createTimeline(eventId, owner, r);
    }

    @Override
    public TimelineResponse update(UUID eventId, UUID id, UUID owner, TimelineRequest r) {
        return events.updateTimeline(eventId, id, owner, r);
    }

    @Override
    public void delete(UUID eventId, UUID id, UUID owner) {
        events.deleteTimeline(eventId, id, owner);
    }
}
