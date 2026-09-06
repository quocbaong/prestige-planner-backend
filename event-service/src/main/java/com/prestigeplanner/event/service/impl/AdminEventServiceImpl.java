package com.prestigeplanner.event.service.impl;

import com.prestigeplanner.event.dto.response.EventResponse;
import com.prestigeplanner.event.service.*;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;

import java.util.*;

@Service
@RequiredArgsConstructor
public class AdminEventServiceImpl implements AdminEventService {
    private final EventApplicationService events;

    @Override
    public List<EventResponse> findAll(String status) {
        return events.adminEvents(status);
    }

    @Override
    public void approve(UUID id) {
        events.adminApprove(id);
    }

    @Override
    public void reject(UUID id) {
        events.adminReject(id);
    }

    @Override
    public void suspend(UUID id) {
        events.adminSuspend(id);
    }

    @Override
    public void bulk(List<UUID> ids, boolean approve) {
        events.adminBulk(ids, approve);
    }
}
