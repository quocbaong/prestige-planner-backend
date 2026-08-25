package com.prestigeplanner.event.controller;

import com.prestigeplanner.event.config.Identity;
import com.prestigeplanner.event.dto.request.UpdateEventSettingRequest;
import com.prestigeplanner.event.dto.response.EventSettingResponse;
import com.prestigeplanner.event.service.EventSettingService;

import lombok.RequiredArgsConstructor;

import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.*;

@RestController
@RequiredArgsConstructor
public class EventSettingController {
    private final EventSettingService settings;

    @GetMapping("/api/v1/admin/settings/event")
    List<EventSettingResponse> list() {
        return settings.findAll();
    }

    @PostMapping("/api/v1/admin/settings/event")
    ResponseEntity<Void> save(Authentication a, @RequestBody UpdateEventSettingRequest r) {
        settings.save(Identity.user(a), r.getSettingKey(), r.getSettingValue(), r.getValueType());
        return ResponseEntity.ok().build();
    }
}
