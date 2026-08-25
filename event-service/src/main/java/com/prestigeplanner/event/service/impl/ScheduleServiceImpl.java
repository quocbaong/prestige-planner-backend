package com.prestigeplanner.event.service.impl;

import com.prestigeplanner.event.dto.request.ScheduleRequest;
import com.prestigeplanner.event.dto.response.ScheduleResponse;
import com.prestigeplanner.event.service.*;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;

import java.util.*;

@Service
@RequiredArgsConstructor
public class ScheduleServiceImpl implements ScheduleService {
    private final EventApplicationService events;

    @Override
    public List<ScheduleResponse> findOwned(UUID eventId, UUID owner) {
        return events.ownerSchedules(eventId, owner);
    }

    @Override
    public ScheduleResponse create(UUID eventId, UUID owner, ScheduleRequest r) {
        return events.createSchedule(eventId, owner, r);
    }

    @Override
    public ScheduleResponse update(UUID eventId, UUID id, UUID owner, ScheduleRequest r) {
        return events.updateSchedule(eventId, id, owner, r);
    }

    @Override
    public void delete(UUID eventId, UUID id, UUID owner) {
        events.deleteSchedule(eventId, id, owner);
    }
}
