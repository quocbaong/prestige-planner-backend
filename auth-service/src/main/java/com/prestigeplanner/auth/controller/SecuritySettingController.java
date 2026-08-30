package com.prestigeplanner.auth.controller;

import com.prestigeplanner.auth.service.SecuritySettingService;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/admin/settings/security")
public class SecuritySettingController {
    private final SecuritySettingService settings;

    public SecuritySettingController(SecuritySettingService settings) {
        this.settings = settings;
    }

    @GetMapping
    public Map<String, String> find() {
        return settings.findOwned();
    }

    @PostMapping
    public Map<String, String> update(
            @AuthenticationPrincipal Jwt jwt, @RequestBody Map<String, String> body) {
        return settings.update(body, authenticatedUserId(jwt));
    }

    private static UUID authenticatedUserId(Jwt jwt) {
        try {
            return UUID.fromString(jwt.getClaimAsString("userId"));
        } catch (RuntimeException exception) {
            throw new AccessDeniedException("Valid JWT userId claim required", exception);
        }
    }
}
