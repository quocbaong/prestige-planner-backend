package com.prestigeplanner.payment.config;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.jwt.Jwt;

import java.util.UUID;

public final class PaymentIdentity {
    public static final String VERIFIED_HEADER = "X-Identity-Verified";

    private PaymentIdentity() {}

    public static UUID user(Authentication authentication, HttpServletRequest request) {
        String value = null;
        if (authentication != null && authentication.getPrincipal() instanceof Jwt jwt) {
            value = jwt.getClaimAsString("userId");
            if (value == null || value.isBlank()) value = jwt.getSubject();
        }
        if ((value == null || value.isBlank())
                && "true".equalsIgnoreCase(request.getHeader(VERIFIED_HEADER))) {
            value = request.getHeader("X-User-Id");
        }
        try { return UUID.fromString(value); }
        catch (Exception e) { throw new AccessDeniedException("Invalid user identity"); }
    }
}
