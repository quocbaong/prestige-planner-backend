package com.prestigeplanner.auth.service.impl;

import com.prestigeplanner.auth.dto.response.AuthResponse;
import com.prestigeplanner.auth.service.*;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class TokenServiceImpl implements TokenService {
    private final AuthApplicationService auth;

    @Override
    public AuthResponse refresh(String token) {
        return auth.refresh(token);
    }
}
