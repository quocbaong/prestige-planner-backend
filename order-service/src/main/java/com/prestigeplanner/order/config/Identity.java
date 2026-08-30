package com.prestigeplanner.order.config;

import com.prestigeplanner.order.dto.request.*;
import com.prestigeplanner.order.dto.response.*;

import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.jwt.Jwt;

import java.util.UUID;

public final class Identity {
    private Identity() {}

    public static UUID user(Authentication authentication) {
        if (authentication == null || !(authentication.getPrincipal() instanceof Jwt jwt))
            throw new AccessDeniedException("Authentication required");
        String value = jwt.getClaimAsString("userId");
        if (value == null || value.isBlank()) value = jwt.getSubject();
        try {
            return UUID.fromString(value);
        } catch (Exception e) {
            throw new AccessDeniedException("Invalid user identity");
        }
    }

    public static String name(Authentication authentication) {
        return claim(authentication, "fullName", "name");
    }

    public static String email(Authentication authentication) {
        String value = claim(authentication, "email");
        return value == null || value.isBlank() ? authentication.getName() : value;
    }

    private static String claim(Authentication authentication, String... names) {
        if (authentication != null && authentication.getPrincipal() instanceof Jwt jwt)
            for (String name : names) {
                String value = jwt.getClaimAsString(name);
                if (value != null && !value.isBlank()) return value;
            }
        return null;
    }
}
