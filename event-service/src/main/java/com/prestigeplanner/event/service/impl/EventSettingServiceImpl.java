package com.prestigeplanner.event.service.impl;

import com.prestigeplanner.event.dto.response.EventSettingResponse;
import com.prestigeplanner.event.service.*;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;

import java.util.*;

@Service
@RequiredArgsConstructor
public class EventSettingServiceImpl implements EventSettingService {
    private final EventApplicationService events;

    @Override
    public List<EventSettingResponse> findAll() {
        return events.settings();
    }

    @Override
    public void save(UUID user, String key, String value, String type) {
        events.setting(user, key, value, type);
    }
}
