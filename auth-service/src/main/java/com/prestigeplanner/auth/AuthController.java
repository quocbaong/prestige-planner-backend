package com.prestigeplanner.auth;

import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import java.util.Map;
import java.util.UUID;

@RestController
class AuthController {
    private final AuthApplicationService auth; private final JwtKeyService keys;
    AuthController(AuthApplicationService auth,JwtKeyService keys){this.auth=auth;this.keys=keys;}
    @PostMapping("/api/v1/auth/register") ResponseEntity<String> register(@Valid @RequestBody RegisterRequest r){auth.register(r);return ResponseEntity.ok("User registered successfully. Please check your email to verify.");}
    @PostMapping("/api/v1/auth/login") AuthResponse login(@Valid @RequestBody LoginRequest r){return auth.login(r);}
    @PostMapping("/api/v1/auth/refresh") AuthResponse refresh(@Valid @RequestBody RefreshTokenRequest r){return auth.refresh(r.refreshToken());}
    @PostMapping("/api/v1/auth/logout") ResponseEntity<String> logout(@RequestHeader(value="Authorization",required=false) String header){UUID id=header!=null&&header.startsWith("Bearer ")?keys.verifiedUserId(header.substring(7)):null;auth.logout(id);return ResponseEntity.ok("Logged out successfully");}
    @PostMapping("/api/v1/auth/verify-otp") ResponseEntity<String> verify(@Valid @RequestBody VerifyOtpRequest r){auth.verifyOtp(r);return ResponseEntity.ok("Email verified successfully");}
    @PostMapping("/api/v1/auth/resend-otp") ResponseEntity<String> resend(@RequestParam String email){auth.resendOtp(email);return ResponseEntity.ok("OTP resent successfully");}
    @PostMapping("/api/v1/auth/forgot-password") ResponseEntity<String> forgot(@RequestParam String email){auth.forgotPassword(email);return ResponseEntity.ok("Reset password email sent");}
    @PostMapping("/api/v1/auth/verify-reset-otp") ResponseEntity<String> verifyReset(@Valid @RequestBody VerifyOtpRequest r){auth.verifyResetOtp(r);return ResponseEntity.ok("OTP verified successfully");}
    @PostMapping("/api/v1/auth/reset-password") ResponseEntity<String> reset(@Valid @RequestBody ResetPasswordRequest r){auth.resetPassword(r);return ResponseEntity.ok("Password reset successfully");}
    @GetMapping("/.well-known/jwks.json") Map<String,Object> jwks(){return keys.jwks();}
}
