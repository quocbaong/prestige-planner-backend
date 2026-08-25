package com.prestigeplanner.auth.service;

import com.prestigeplanner.auth.dto.request.LoginRequest;
import com.prestigeplanner.auth.dto.response.AuthResponse;

import java.util.UUID;

public interface AuthenticationService {
    AuthResponse login(LoginRequest request);

    void logout(UUID userId);
}
