package com.prestigeplanner.user.controller;

import com.prestigeplanner.user.service.BrandingSettingService;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/admin/settings/branding")
public class BrandingSettingController {
    private final BrandingSettingService settings;

    public BrandingSettingController(BrandingSettingService settings) {
        this.settings = settings;
    }

    @GetMapping
    public Map<String, String> find() {
        return settings.findOwned();
    }

    @PostMapping
    public Map<String, String> update(Authentication authentication, @RequestBody Map<String, String> body) {
        return settings.update(body, userId(authentication));
    }

    private static UUID userId(Authentication authentication) {
        Jwt jwt = (Jwt) authentication.getPrincipal();
        return UUID.fromString(jwt.getClaimAsString("userId"));
    }
}
