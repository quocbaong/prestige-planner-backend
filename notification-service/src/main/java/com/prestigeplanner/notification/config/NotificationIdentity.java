package com.prestigeplanner.notification.config;

import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.jwt.Jwt;

import java.util.UUID;

public final class NotificationIdentity {
    private NotificationIdentity() {}

    public static UUID userId(Authentication authentication) {
        if (authentication == null || !(authentication.getPrincipal() instanceof Jwt jwt))
            throw new AccessDeniedException("Authentication required");
        String value = jwt.getClaimAsString("userId");
        if (value == null || value.isBlank()) value = jwt.getSubject();
        try { return UUID.fromString(value); }
        catch (Exception ex) { throw new AccessDeniedException("Invalid user identity"); }
    }
}
