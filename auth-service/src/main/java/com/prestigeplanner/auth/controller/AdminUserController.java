package com.prestigeplanner.auth.controller;

import com.prestigeplanner.auth.service.AuthApplicationService;

import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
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

    @PatchMapping("/{userId}/role")
    public Map<String, String> grantRole(@PathVariable UUID userId, @RequestBody RoleRequest body) {
        String role = auth.grantRole(userId, body == null ? null : body.role());
        return Map.of("userId", userId.toString(), "role", role);
    }
}
