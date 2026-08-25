package com.prestigeplanner.auth.controller;

import com.prestigeplanner.auth.dto.request.RefreshTokenRequest;
import com.prestigeplanner.auth.dto.response.AuthResponse;
import com.prestigeplanner.auth.service.TokenService;

import jakarta.validation.Valid;

import lombok.RequiredArgsConstructor;

import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
public class TokenController {
    private final TokenService tokens;

    @PostMapping("/api/v1/auth/refresh")
    AuthResponse refresh(@Valid @RequestBody RefreshTokenRequest request) {
        return tokens.refresh(request.getRefreshToken());
    }
}
