package com.prestigeplanner.user.controller;

import com.prestigeplanner.user.dto.request.UpdateProfileRequest;
import com.prestigeplanner.user.dto.response.UserResponse;
import com.prestigeplanner.user.service.UserService;

import lombok.RequiredArgsConstructor;

import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;
import java.util.List;
import com.prestigeplanner.user.dto.response.NotificationRecipientResponse;

@RestController
@RequiredArgsConstructor
public class UserController {
    private final UserService users;

    @GetMapping("/internal/users/{id}")
    UserResponse internal(@PathVariable UUID id) {
        return users.find(id);
    }

    @GetMapping("/internal/notification-recipients")
    List<NotificationRecipientResponse> notificationRecipients(@RequestParam(defaultValue = "all") String target) {
        return users.notificationRecipients(target);
    }

    @GetMapping("/api/v1/users")
    List<UserResponse> findAll() {
        return users.findAll();
    }

    @PatchMapping("/api/v1/users/{id}/verification")
    UserResponse toggleVerification(
            @PathVariable UUID id,
            @RequestParam boolean verified) {
        return users.updateVerification(id, verified);
    }

    @PutMapping("/api/v1/users/profile")
    UserResponse update(
            @org.springframework.security.core.annotation.AuthenticationPrincipal Jwt jwt,
            @RequestBody UpdateProfileRequest request) {
        UUID id = UUID.fromString(jwt.getClaimAsString("userId"));
        return users.update(id, request);
    }
}
