package com.prestigeplanner.user.controller;

import com.prestigeplanner.user.dto.request.UpdateProfileRequest;
import com.prestigeplanner.user.dto.response.UserResponse;
import com.prestigeplanner.user.service.UserService;

import lombok.RequiredArgsConstructor;

import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequiredArgsConstructor
public class UserController {
    private final UserService users;

    @GetMapping("/internal/users/{id}")
    UserResponse internal(@PathVariable UUID id) {
        return users.find(id);
    }

    @PutMapping("/api/v1/users/profile")
    UserResponse update(
            @org.springframework.security.core.annotation.AuthenticationPrincipal Jwt jwt,
            @RequestBody UpdateProfileRequest request) {
        UUID id = UUID.fromString(jwt.getClaimAsString("userId"));
        return users.update(id, request);
    }
}
