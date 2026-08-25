package com.prestigeplanner.event.service.impl;

import com.prestigeplanner.event.dto.request.*;
import com.prestigeplanner.event.dto.response.*;
import com.prestigeplanner.event.service.*;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;

import java.util.*;

@Service
@RequiredArgsConstructor
public class EventManagementServiceImpl implements EventManagementService {
    private final EventApplicationService events;

    @Override
    public EventResponse create(UUID owner, CreateEventRequest r) {
        return events.create(owner, r);
    }

    @Override
    public List<EventSummaryResponse> findByOwner(UUID owner) {
        return events.ownerEvents(owner);
    }

    @Override
    public EventResponse findOwned(UUID id, UUID owner) {
        return events.ownerEvent(id, owner);
    }

    @Override
    public EventResponse update(UUID id, UUID owner, UpdateEventRequest r) {
        return events.update(id, owner, r);
    }

    @Override
    public void delete(UUID id, UUID owner) {
        events.delete(id, owner);
    }

    @Override
    public EventResponse publish(UUID id, UUID owner) {
        return events.publish(id, owner);
    }

    @Override
    public EventResponse submit(UUID id, UUID owner) {
        return events.submit(id, owner);
    }

    @Override
    public EventResponse toggleSales(UUID id, UUID owner) {
        return events.toggleSales(id, owner);
    }
}
