package com.prestigeplanner.auth.service;

import com.prestigeplanner.auth.entity.SecuritySetting;
import com.prestigeplanner.auth.repository.SecuritySettingRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Service
public class SecuritySettingService {
    private static final Set<String> OWNED_KEYS = Set.of(
            "security.twoFactorEnabled",
            "security.sessionTimeout",
            "security.minPasswordLength");

    private final SecuritySettingRepository settings;

    public SecuritySettingService(SecuritySettingRepository settings) {
        this.settings = settings;
    }

    @Transactional(readOnly = true)
    public Map<String, String> findOwned() {
        Map<String, String> result = new LinkedHashMap<>();
        settings.findAll().stream()
                .filter(setting -> OWNED_KEYS.contains(setting.getKey()))
                .sorted(java.util.Comparator.comparing(SecuritySetting::getKey))
                .forEach(setting -> result.put(setting.getKey(), setting.getValue()));
        return result;
    }

    @Transactional
    public Map<String, String> update(Map<String, String> requested, UUID updatedBy) {
        if (requested == null) {
            throw new IllegalArgumentException("Security settings body is required");
        }
        requested.forEach((key, value) -> {
            validate(key, value);
            settings.save(SecuritySetting.builder()
                    .key(key)
                    .value(value.trim())
                    .updatedBy(updatedBy)
                    .build());
        });
        return findOwned();
    }

    private static void validate(String key, String value) {
        if (!OWNED_KEYS.contains(key)) {
            throw new IllegalArgumentException("Setting is not owned by Auth: " + key);
        }
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Setting value is required: " + key);
        }
        String normalized = value.trim();
        switch (key) {
            case "security.twoFactorEnabled" -> {
                if (!normalized.equals("true") && !normalized.equals("false")) {
                    throw new IllegalArgumentException("security.twoFactorEnabled must be true or false");
                }
            }
            case "security.sessionTimeout" -> validateRange(key, normalized, 5, 1440);
            case "security.minPasswordLength" -> validateRange(key, normalized, 8, 128);
            default -> throw new IllegalArgumentException("Setting is not owned by Auth: " + key);
        }
    }

    private static void validateRange(String key, String value, int minimum, int maximum) {
        try {
            int parsed = Integer.parseInt(value.replaceAll("[^0-9]", ""));
            if (parsed < minimum || parsed > maximum) {
                throw new IllegalArgumentException(key + " must be between " + minimum + " and " + maximum);
            }
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException(key + " must be numeric", exception);
        }
    }
}
