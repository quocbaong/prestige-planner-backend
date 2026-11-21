package com.prestigeplanner.auth.controller;

import com.prestigeplanner.auth.dto.request.*;
import com.prestigeplanner.auth.service.PasswordRecoveryService;
import com.prestigeplanner.auth.web.RefreshCookieFactory;

import jakarta.validation.Valid;

import lombok.RequiredArgsConstructor;

import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequiredArgsConstructor
public class PasswordController {
    private final PasswordRecoveryService passwords;

    @PostMapping("/api/v1/auth/forgot-password")
    ResponseEntity<String> forgot(@RequestParam String email) {
        passwords.forgot(email);
        return ResponseEntity.ok("Reset password email sent");
    }

    @PostMapping("/api/v1/auth/verify-reset-otp")
    ResponseEntity<String> verify(@Valid @RequestBody VerifyOtpRequest request) {
        passwords.verify(request);
        return ResponseEntity.ok("OTP verified successfully");
    }

    @PostMapping("/api/v1/auth/reset-password")
    ResponseEntity<String> reset(@Valid @RequestBody ResetPasswordRequest request) {
        passwords.reset(request);
        return ResponseEntity.ok("Password reset successfully");
    }

    /**
     * The refresh cookie rides along because its Path is /api/v1/auth: it names the session making the
     * change, which is the one session that survives it. Only a user's access token may call this --
     * a service token carries no password to check and must not be able to replace one.
     */
    @PostMapping("/api/v1/auth/change-password")
    ResponseEntity<String> change(
            @AuthenticationPrincipal Jwt jwt,
            @CookieValue(value = RefreshCookieFactory.NAME, required = false) String refreshCookie,
            @Valid @RequestBody ChangePasswordRequest request) {
        if (!"access".equals(jwt.getClaimAsString("typ")))
            throw new AccessDeniedException("A user access token is required");
        UUID userId;
        try {
            userId = UUID.fromString(jwt.getClaimAsString("userId"));
        } catch (RuntimeException e) {
            throw new AccessDeniedException("Valid JWT userId claim required", e);
        }
        passwords.change(userId, request, refreshCookie);
        return ResponseEntity.ok("Password changed successfully");
    }
}
