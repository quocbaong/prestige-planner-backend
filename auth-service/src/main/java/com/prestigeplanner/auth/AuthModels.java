package com.prestigeplanner.auth;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.UUID;

final class AuthModels { private AuthModels() {} }

record LoginRequest(@NotBlank @Email String email, @NotBlank String password) {}
record RegisterRequest(@NotBlank String fullName, @NotBlank @Email String email,
                       @NotBlank @Size(min=6) String password, String role, String companyName) {}
record RefreshTokenRequest(@NotBlank String refreshToken) {}
record VerifyOtpRequest(@NotBlank @Email String email,
                        @NotBlank @Pattern(regexp="^\\d{6}$") String otp) {}
record ResetPasswordRequest(@NotBlank @Email String email, @NotBlank String otp,
                            @NotBlank @Size(min=6) String newPassword) {}
record UserResponse(UUID id, String email, String fullName, String role, Boolean isVerified,
                    String phone, String website, String address) {}
record AuthResponse(String accessToken, String refreshToken, UserResponse user) {}
record Credential(UUID userId, String email, String passwordHash, String role,
                  boolean verified, boolean active) {}
