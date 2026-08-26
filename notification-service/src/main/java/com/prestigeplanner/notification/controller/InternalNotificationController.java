package com.prestigeplanner.notification.controller;

import com.prestigeplanner.notification.dto.*;
import com.prestigeplanner.notification.service.*;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/internal/notifications")
@RequiredArgsConstructor
public class InternalNotificationController {
    private final NotificationEventService events;
    private final EmailDeliveryService emails;
    @Value("${prestigeplanner.notification.internal-token:local-phase8-notification-token}") private String token;

    @PostMapping("/events")
    public ResponseEntity<Void> event(@RequestHeader(value = "X-Notification-Internal-Token", required = false) String supplied,
                                      @RequestBody InternalEventRequest request) {
        authorize(supplied); events.accept(request); return ResponseEntity.accepted().build();
    }

    @PostMapping("/emails")
    public ResponseEntity<Void> email(@RequestHeader(value = "X-Notification-Internal-Token", required = false) String supplied,
                                      @RequestBody EmailRequest request) {
        authorize(supplied); emails.queue(request); return ResponseEntity.accepted().build();
    }

    private void authorize(String supplied) {
        if (token == null || token.isBlank() || !token.equals(supplied)) throw new org.springframework.security.access.AccessDeniedException("Invalid internal token");
    }
}
