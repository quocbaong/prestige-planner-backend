package com.prestigeplanner.event.service;

import com.prestigeplanner.event.dto.response.EventSettingResponse;

import java.util.*;

public interface EventSettingService {
    List<EventSettingResponse> findAll();

    void save(UUID user, String key, String value, String type);
}
