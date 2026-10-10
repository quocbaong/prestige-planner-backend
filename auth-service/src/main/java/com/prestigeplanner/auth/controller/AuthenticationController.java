package com.prestigeplanner.auth.controller;

import com.prestigeplanner.auth.dto.request.LoginRequest;
import com.prestigeplanner.auth.dto.response.AuthResponse;
import com.prestigeplanner.auth.service.*;

import jakarta.validation.Valid;

import lombok.RequiredArgsConstructor;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.*;

@RestController
@RequiredArgsConstructor
public class AuthenticationController {
    private final AuthenticationService authentication;
    private final JwtKeyService keys;

    @PostMapping("/api/v1/auth/login")
    AuthResponse login(@Valid @RequestBody LoginRequest request) {
        return authentication.login(request);
    }

    @PostMapping("/api/v1/auth/google")
    AuthResponse googleLogin(@Valid @RequestBody com.prestigeplanner.auth.dto.request.GoogleAuthRequest request) {
        return authentication.googleLogin(request);
    }

    @PostMapping("/api/v1/auth/logout")
    ResponseEntity<String> logout(
            @RequestHeader(value = "Authorization", required = false) String header) {
        UUID id =
                header != null && header.startsWith("Bearer ")
                        ? keys.verifiedUserId(header.substring(7))
                        : null;
        authentication.logout(id);
        return ResponseEntity.ok("Logged out successfully");
    }

    @GetMapping("/.well-known/jwks.json")
    Map<String, Object> jwks() {
        return keys.jwks();
    }
}
