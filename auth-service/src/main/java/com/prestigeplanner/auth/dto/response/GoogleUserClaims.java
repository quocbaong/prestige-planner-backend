package com.prestigeplanner.auth.dto.response;

public record GoogleUserClaims(
        String email,
        String name,
        String picture,
        String sub,
        boolean emailVerified
) {}
