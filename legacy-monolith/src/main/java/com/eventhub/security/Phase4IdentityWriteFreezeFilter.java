package com.eventhub.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Set;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class Phase4IdentityWriteFreezeFilter extends OncePerRequestFilter {
    private static final Set<String> SAFE_METHODS = Set.of("GET", "HEAD", "OPTIONS");
    private final boolean identityWritesEnabled;

    public Phase4IdentityWriteFreezeFilter(
            @Value("${app.migration.identity-writes-enabled:true}") boolean identityWritesEnabled) {
        this.identityWritesEnabled = identityWritesEnabled;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String path = request.getRequestURI();
        boolean identityPath = path.equals("/api/v1/auth") || path.startsWith("/api/v1/auth/")
                || path.equals("/api/v1/users") || path.startsWith("/api/v1/users/")
                || path.equals("/api/v1/admin/feedback") || path.startsWith("/api/v1/admin/feedback/");
        if (identityWritesEnabled || SAFE_METHODS.contains(request.getMethod()) || !identityPath) {
            chain.doFilter(request, response);
            return;
        }
        response.setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType("application/json");
        response.getWriter().write("{\"code\":\"PHASE4_LEGACY_WRITES_FROZEN\",\"message\":\"Identity writes are owned by Auth/User services\"}");
    }
}