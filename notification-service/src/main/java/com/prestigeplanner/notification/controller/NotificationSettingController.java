package com.prestigeplanner.notification.controller;

import com.prestigeplanner.notification.config.NotificationIdentity;
import com.prestigeplanner.notification.service.NotificationSettingService;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api/v1/admin/settings/notification")
public class NotificationSettingController {
    private final NotificationSettingService settings;

    public NotificationSettingController(NotificationSettingService settings) {
        this.settings = settings;
    }

    @GetMapping
    public Map<String, String> find() {
        return settings.findOwned();
    }

    @PostMapping
    public Map<String, String> update(Authentication authentication, @RequestBody Map<String, String> body) {
        return settings.update(body, NotificationIdentity.userId(authentication));
    }
}
