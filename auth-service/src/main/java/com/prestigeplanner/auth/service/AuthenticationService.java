package com.prestigeplanner.auth.service;

import com.prestigeplanner.auth.dto.request.GoogleAuthRequest;
import com.prestigeplanner.auth.dto.request.LoginRequest;
import com.prestigeplanner.auth.dto.response.AuthResponse;

import java.util.UUID;

public interface AuthenticationService {
    AuthResponse login(LoginRequest request);

    AuthResponse googleLogin(GoogleAuthRequest request);

    /**
     * Ends a session.
     *
     * @param userId the caller, when the access token still verifies -- otherwise null
     * @param refreshToken the token the caller presented, if any. It names a single session even when
     *     the access token has already expired, which is exactly when someone returns to log out.
     */
    void logout(UUID userId, String refreshToken);
}

