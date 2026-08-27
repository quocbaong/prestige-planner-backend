package com.prestigeplanner.user.service;

import com.prestigeplanner.user.entity.BrandingSetting;
import com.prestigeplanner.user.repository.BrandingSettingRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Service
public class BrandingSettingService {
    private static final Set<String> OWNED_KEYS = Set.of(
            "branding.primaryColor", "branding.fontFamily", "branding.logoUrl");

    private final BrandingSettingRepository settings;

    public BrandingSettingService(BrandingSettingRepository settings) {
        this.settings = settings;
    }

    @Transactional(readOnly = true)
    public Map<String, String> findOwned() {
        Map<String, String> result = new LinkedHashMap<>();
        settings.findAll().stream()
                .filter(setting -> OWNED_KEYS.contains(setting.getKey()))
                .sorted(java.util.Comparator.comparing(BrandingSetting::getKey))
                .forEach(setting -> result.put(setting.getKey(), setting.getValue()));
        return result;
    }

    @Transactional
    public Map<String, String> update(Map<String, String> requested, UUID updatedBy) {
        if (requested == null) {
            throw new IllegalArgumentException("Branding settings body is required");
        }
        requested.forEach((key, value) -> {
            validate(key, value);
            settings.save(BrandingSetting.builder()
                    .key(key)
                    .value(value.trim())
                    .updatedBy(updatedBy)
                    .build());
        });
        return findOwned();
    }

    private static void validate(String key, String value) {
        if (!OWNED_KEYS.contains(key)) {
            throw new IllegalArgumentException("Setting is not owned by User: " + key);
        }
        if (value == null) {
            throw new IllegalArgumentException("Setting value is required: " + key);
        }
        String normalized = value.trim();
        switch (key) {
            case "branding.primaryColor" -> {
                if (!normalized.matches("#[0-9a-fA-F]{6}")) {
                    throw new IllegalArgumentException("branding.primaryColor must be a six-digit hex color");
                }
            }
            case "branding.fontFamily" -> {
                if (normalized.isBlank() || normalized.length() > 100) {
                    throw new IllegalArgumentException("branding.fontFamily must contain 1 to 100 characters");
                }
            }
            case "branding.logoUrl" -> validateLogoUrl(normalized);
            default -> throw new IllegalArgumentException("Setting is not owned by User: " + key);
        }
    }

    private static void validateLogoUrl(String value) {
        if (value.isBlank()) {
            return;
        }
        try {
            URI uri = URI.create(value);
            if (!("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
                    || uri.getHost() == null) {
                throw new IllegalArgumentException("branding.logoUrl must be an HTTP(S) URL");
            }
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException("branding.logoUrl must be an HTTP(S) URL", exception);
        }
    }
}
