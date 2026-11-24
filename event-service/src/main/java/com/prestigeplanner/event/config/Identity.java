package com.prestigeplanner.event.config;

import com.prestigeplanner.event.dto.request.*;
import com.prestigeplanner.event.dto.response.*;

import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.jwt.Jwt;

import java.util.UUID;

public final class Identity {
    private Identity() {}

    public static UUID user(Authentication a) {
        if (a == null || !(a.getPrincipal() instanceof Jwt j))
            throw new AccessDeniedException("Authentication required");
        String id = j.getClaimAsString("userId");
        if (id == null) id = j.getSubject();
        try {
            return UUID.fromString(id);
        } catch (Exception e) {
            throw new AccessDeniedException("Invalid user identity");
        }
    }

    public static String email(Authentication a) {
        if (a == null || !(a.getPrincipal() instanceof Jwt j))
            throw new AccessDeniedException("Authentication required");
        String email = j.getClaimAsString("email");
        if (email != null && !email.isBlank()) return email.trim();
        String sub = j.getSubject();
        if (sub != null && sub.contains("@")) return sub.trim();
        return "";
    }
}
