package com.prestigeplanner.notification.controller;

import com.prestigeplanner.notification.config.NotificationIdentity;
import com.prestigeplanner.notification.dto.NotificationResponse;
import com.prestigeplanner.notification.service.NotificationQueryService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.*;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.*;

@RestController
@RequestMapping("/api/v1/notifications")
@RequiredArgsConstructor
public class NotificationController {
    private final NotificationQueryService service;

    @GetMapping
    public List<NotificationResponse> list(Authentication authentication) { return service.list(NotificationIdentity.userId(authentication)); }

    @PostMapping("/{id}/read")
    public ResponseEntity<Void> read(@PathVariable UUID id, Authentication authentication) {
        UUID userId = NotificationIdentity.userId(authentication);
        if (!service.markRead(userId, id)) return ResponseEntity.notFound().build();
        return ResponseEntity.ok().build();
    }

    @PostMapping("/read-all")
    public ResponseEntity<Void> readAll(Authentication authentication) { service.markAllRead(NotificationIdentity.userId(authentication)); return ResponseEntity.ok().build(); }
}
