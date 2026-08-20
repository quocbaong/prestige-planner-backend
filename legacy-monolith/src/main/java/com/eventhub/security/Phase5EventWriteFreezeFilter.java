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
import java.util.Set;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 11)
public class Phase5EventWriteFreezeFilter extends OncePerRequestFilter {
    private static final Set<String> MUTATING = Set.of("POST","PUT","PATCH","DELETE");
    private final boolean writesEnabled;

    public Phase5EventWriteFreezeFilter(@Value("${app.migration.legacy-event-writes-enabled:true}") boolean writesEnabled) {
        this.writesEnabled = writesEnabled;
    }

    @Override protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain) throws ServletException, IOException {
        String path=request.getRequestURI();
        boolean eventOwned=path.startsWith("/api/v1/organizer/events")||path.startsWith("/api/v1/organizer/venues")||path.startsWith("/api/v1/organizer/templates")||path.startsWith("/api/v1/admin/events")||path.startsWith("/api/v1/attendee/reviews");
        boolean invitationAccept="GET".equals(request.getMethod())&&path.matches("/api/v1/invitations/[^/]+/accept");
        if(!writesEnabled&&((eventOwned&&MUTATING.contains(request.getMethod()))||invitationAccept)){
            response.setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
            response.setContentType("application/json");
            response.getWriter().write("{\"code\":\"PHASE5_LEGACY_EVENT_WRITES_FROZEN\",\"message\":\"Event writes are owned by Event Service\"}");return;
        }
        chain.doFilter(request,response);
    }
}
