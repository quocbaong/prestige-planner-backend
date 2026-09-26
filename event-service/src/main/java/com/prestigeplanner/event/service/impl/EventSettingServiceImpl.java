package com.prestigeplanner.event.service.impl;

import com.prestigeplanner.event.dto.response.EventSettingResponse;
import com.prestigeplanner.event.entity.EventSetting;
import com.prestigeplanner.event.repository.EventSettingRepository;
import com.prestigeplanner.event.service.EventSettingService;

import lombok.RequiredArgsConstructor;

import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class EventSettingServiceImpl implements EventSettingService {
    private static final String EVENT_NAMESPACE = "event.";
    private static final String NAMESPACE_ONLY = "Only event namespace settings are owned here";
    private static final String VALUE_REQUIRED = "settingValue is required";
    private static final String DEFAULT_TYPE = "string";

    private final EventSettingRepository settings;

    @Override
    public List<EventSettingResponse> findAll() {
        return settings.findAll(Sort.by("key")).stream()
                .map(EventSettingServiceImpl::response)
                .toList();
    }

    /**
     * The key is the primary key, so a second save for a key already in the table is an update.
     * {@code updatedAt} is written here rather than left to a column default - the column has none.
     */
    @Override
    public void save(UUID user, String key, String value, String type) {
        // The key is checked before the value: a request wrong in both ways reports the key, which
        // is what the characterization test pins.
        if (key == null || !key.startsWith(EVENT_NAMESPACE)) throw badRequest(NAMESPACE_ONLY);
        if (value == null) throw badRequest(VALUE_REQUIRED);
        EventSetting setting =
                settings.findById(key).orElseGet(() -> EventSetting.builder().key(key).build());
        setting.setValue(value);
        // value_type is only a label: nothing parses the value against it, so a setting typed
        // "boolean" happily holds a value that is not one.
        setting.setValueType(type == null ? DEFAULT_TYPE : type);
        setting.setUpdatedBy(user);
        setting.setUpdatedAt(Instant.now());
        settings.save(setting);
    }

    /**
     * Three of the five columns. When and by whom a setting was last changed are stored and never
     * served, which is what {@code EventSettingResponse} is pinned to.
     */
    private static EventSettingResponse response(EventSetting setting) {
        return new EventSettingResponse(
                setting.getKey(), setting.getValue(), setting.getValueType());
    }

    /**
     * Duplicated from {@code EventApplicationService} on purpose - the god-class answers with a
     * {@code ResponseStatusException} and so must this, to keep the 400 the test pins.
     */
    private static ResponseStatusException badRequest(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
