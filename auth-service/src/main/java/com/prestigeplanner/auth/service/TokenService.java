package com.prestigeplanner.auth.service;

import com.prestigeplanner.auth.dto.response.AuthResponse;

public interface TokenService {
    AuthResponse refresh(String token);
}
