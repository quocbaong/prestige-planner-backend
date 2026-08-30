package com.prestigeplanner.auth.controller;

import com.prestigeplanner.auth.dto.request.*;
import com.prestigeplanner.auth.service.PasswordRecoveryService;

import jakarta.validation.Valid;

import lombok.RequiredArgsConstructor;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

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
}
