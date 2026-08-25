package com.prestigeplanner.ticket.config;

import com.prestigeplanner.ticket.dto.request.*;
import com.prestigeplanner.ticket.dto.response.*;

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
import java.util.Set;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class TicketWriteFreezeFilter extends OncePerRequestFilter {
    private static final Set<String> MUTATING_METHODS = Set.of("POST", "PUT", "PATCH", "DELETE");
    private final boolean writesEnabled;

    public TicketWriteFreezeFilter(
            @Value("${prestigeplanner.ticket.writes-enabled:true}") boolean writesEnabled) {
        this.writesEnabled = writesEnabled;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (!writesEnabled
                && MUTATING_METHODS.contains(request.getMethod())
                && isTicketWrite(request.getRequestURI())) {
            response.setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
            response.setContentType("application/json");
            response.getWriter()
                    .write(
                            "{\"code\":\"PHASE6_TICKET_WRITES_FROZEN\",\"message\":\"Ticket writes"
                                    + " are temporarily frozen\"}");
            return;
        }
        chain.doFilter(request, response);
    }

    private boolean isTicketWrite(String path) {
        return path.contains("/ticket-types")
                || path.contains("/internal/tickets/issue")
                || path.contains("/internal/tickets/repair-issue")
                || path.matches(".*/internal/tickets/[^/]+/confirm$")
                || path.contains("/internal/event-compatibility/events/")
                || path.endsWith("/tickets/check-in");
    }
}
