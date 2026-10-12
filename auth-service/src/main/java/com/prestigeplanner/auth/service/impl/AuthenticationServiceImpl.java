package com.prestigeplanner.auth.service.impl;

import com.prestigeplanner.auth.dto.request.LoginRequest;
import com.prestigeplanner.auth.dto.response.AuthResponse;
import com.prestigeplanner.auth.service.*;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
@RequiredArgsConstructor
public class AuthenticationServiceImpl implements AuthenticationService {
    private final AuthApplicationService auth;

    @Override
    public AuthResponse login(LoginRequest request) {
        return auth.login(request);
    }

    @Override
    public void logout(UUID userId, String refreshToken) {
        auth.logout(userId, refreshToken);
    }
}
