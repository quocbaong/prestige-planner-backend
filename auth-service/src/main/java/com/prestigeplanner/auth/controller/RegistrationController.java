package com.prestigeplanner.auth.controller;

import com.prestigeplanner.auth.dto.request.*;
import com.prestigeplanner.auth.service.RegistrationService;

import jakarta.validation.Valid;

import lombok.RequiredArgsConstructor;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
public class RegistrationController {
    private final RegistrationService registration;

    @PostMapping("/api/v1/auth/register")
    ResponseEntity<String> register(@Valid @RequestBody RegisterRequest request) {
        registration.register(request);
        return ResponseEntity.ok(
                "User registered successfully. Please check your email to verify.");
    }

    @PostMapping("/api/v1/auth/verify-otp")
    ResponseEntity<String> verify(@Valid @RequestBody VerifyOtpRequest request) {
        registration.verify(request);
        return ResponseEntity.ok("Email verified successfully");
    }

    @PostMapping("/api/v1/auth/resend-otp")
    ResponseEntity<String> resend(@RequestParam String email) {
        registration.resend(email);
        return ResponseEntity.ok("OTP resent successfully");
    }
}
