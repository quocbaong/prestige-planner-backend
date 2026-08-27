package com.prestigeplanner.notification.service;

import com.prestigeplanner.notification.entity.NotificationSetting;
import com.prestigeplanner.notification.repository.NotificationSettingRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;
import java.util.UUID;

@Service
public class NotificationSettingService {
    public static final String SENDGRID_ACTIVE = "api.sendGridActive";

    private final NotificationSettingRepository settings;

    public NotificationSettingService(NotificationSettingRepository settings) {
        this.settings = settings;
    }

    @Transactional(readOnly = true)
    public Map<String, String> findOwned() {
        return settings.findById(SENDGRID_ACTIVE)
                .map(setting -> Map.of(SENDGRID_ACTIVE, setting.getValue()))
                .orElseGet(Map::of);
    }

    @Transactional
    public Map<String, String> update(Map<String, String> requested, UUID updatedBy) {
        if (requested == null) {
            throw new IllegalArgumentException("Notification settings body is required");
        }
        requested.forEach((key, value) -> {
            if (!SENDGRID_ACTIVE.equals(key)) {
                throw new IllegalArgumentException("Setting is not owned by Notification: " + key);
            }
            if (!"true".equals(value) && !"false".equals(value)) {
                throw new IllegalArgumentException("api.sendGridActive must be true or false");
            }
            settings.save(NotificationSetting.builder()
                    .key(key)
                    .value(value)
                    .updatedBy(updatedBy)
                    .build());
        });
        return findOwned();
    }
}
