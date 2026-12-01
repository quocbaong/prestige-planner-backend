package com.prestigeplanner.event.service;

import com.prestigeplanner.event.dto.request.*;
import com.prestigeplanner.event.dto.response.*;
import com.prestigeplanner.event.support.IdempotencyGuard;

import java.util.*;

public interface EventManagementService {
    EventResponse create(UUID owner, CreateEventRequest r);

    IdempotencyGuard.Result<EventResponse> create(UUID owner, CreateEventRequest r, String key);

    List<EventSummaryResponse> findByOwner(UUID owner);

    EventResponse findOwned(UUID id, UUID owner);

    EventResponse update(UUID id, UUID owner, UpdateEventRequest r);

    void delete(UUID id, UUID owner);

    EventResponse publish(UUID id, UUID owner);

    EventResponse submit(UUID id, UUID owner);

    EventResponse toggleSales(UUID id, UUID owner);

    OnlineConfigResponse getOnlineConfig(UUID eventId, UUID owner);

    OnlineConfigResponse updateOnlineConfig(UUID eventId, UUID owner, OnlineConfigRequest request);
}
