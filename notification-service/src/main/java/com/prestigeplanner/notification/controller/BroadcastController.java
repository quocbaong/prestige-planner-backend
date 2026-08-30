package com.prestigeplanner.notification.controller;

import com.prestigeplanner.notification.config.NotificationIdentity;
import com.prestigeplanner.notification.dto.BroadcastPageResponse;
import com.prestigeplanner.notification.dto.BroadcastRequest;
import com.prestigeplanner.notification.service.BroadcastService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/admin/broadcast")
@RequiredArgsConstructor
public class BroadcastController {
    private final BroadcastService service;
    @GetMapping public BroadcastPageResponse page() { return service.page(); }
    @PostMapping public ResponseEntity<Void> send(@RequestBody BroadcastRequest request, Authentication authentication) {
        service.send(request, NotificationIdentity.userId(authentication)); return ResponseEntity.ok().build();
    }
}
