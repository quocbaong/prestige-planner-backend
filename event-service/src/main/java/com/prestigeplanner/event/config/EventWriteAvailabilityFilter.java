package com.prestigeplanner.event.config;

import com.prestigeplanner.event.dto.request.*;
import com.prestigeplanner.event.dto.response.*;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Set;

@Component
class EventWriteAvailabilityFilter extends OncePerRequestFilter {
    private static final Set<String> MUTATING = Set.of("POST", "PUT", "PATCH", "DELETE");

    @Value("${prestigeplanner.event.writes-enabled:true}")
    boolean writesEnabled;

    @Override
    protected void doFilterInternal(
            HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        boolean invitationAccept =
                "GET".equals(request.getMethod())
                        && request.getRequestURI().matches("/api/v1/invitations/[^/]+/accept");
        if (!writesEnabled && (MUTATING.contains(request.getMethod()) || invitationAccept)) {
            response.sendError(
                    HttpServletResponse.SC_SERVICE_UNAVAILABLE,
                    "Event writer is frozen for reconciliation");
            return;
        }
        chain.doFilter(request, response);
    }
}
