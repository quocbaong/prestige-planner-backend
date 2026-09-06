package com.prestigeplanner.event.service;

import com.prestigeplanner.event.dto.response.EventResponse;

import java.util.*;

public interface AdminEventService {
    List<EventResponse> findAll(String status);

    void approve(UUID id);

    void reject(UUID id);

    void suspend(UUID id);

    void bulk(List<UUID> ids, boolean approve);
}
