package com.prestigeplanner.auth.controller;

import com.prestigeplanner.auth.service.AuthApplicationService;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;
import java.util.UUID;

/** Admin-only (SecurityConfig); the role lives here because it is a claim of the access token. */
@RestController
@RequestMapping("/api/v1/admin/users")
public class AdminUserController {
    private final AuthApplicationService auth;

    public AdminUserController(AuthApplicationService auth) {
        this.auth = auth;
    }

    record RoleRequest(String role) {}
    record StatusRequest(String status) {}

    @PatchMapping("/{userId}/status")
    public Map<String, String> changeStatus(
            @PathVariable UUID userId, @RequestBody StatusRequest body, @AuthenticationPrincipal Jwt jwt) {
        UUID adminId;
        try {
            adminId = UUID.fromString(jwt.getClaimAsString("userId"));
        } catch (RuntimeException ex) {
            throw new AccessDeniedException("Invalid user identity");
        }
        String status = auth.changeStatus(adminId, userId, body == null ? null : body.status());
        return Map.of("userId", userId.toString(), "status", status);
    }

    @PatchMapping("/{userId}/role")
    public Map<String, String> grantRole(@PathVariable UUID userId, @RequestBody RoleRequest body) {
        String role = auth.grantRole(userId, body == null ? null : body.role());
        return Map.of("userId", userId.toString(), "role", role);
    }

    @PostMapping("/{userId}/role/revoke")
    public Map<String, String> revokeRole(@PathVariable UUID userId) {
        return Map.of("userId", userId.toString(), "role", auth.revokeRole(userId));
    }
}
