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
@Order(Ordered.HIGHEST_PRECEDENCE + 12)
public class Phase6CommerceWriteFreezeFilter extends OncePerRequestFilter {
    private static final Set<String> MUTATING=Set.of("POST","PUT","PATCH","DELETE");
    private final boolean enabled;
    public Phase6CommerceWriteFreezeFilter(@Value("${app.migration.legacy-ticket-order-writes-enabled:true}") boolean enabled){this.enabled=enabled;}
    @Override protected void doFilterInternal(HttpServletRequest req,HttpServletResponse res,FilterChain chain)throws ServletException,IOException{
        String p=req.getRequestURI();boolean commerce=p.contains("/ticket-types")||p.contains("/registrations")||p.contains("/tickets");
        if(!enabled&&commerce&&MUTATING.contains(req.getMethod())){res.setStatus(503);res.setContentType("application/json");res.getWriter().write("{\"code\":\"PHASE6_LEGACY_COMMERCE_WRITES_FROZEN\",\"message\":\"Ticket and Order writes are owned by their services\"}");return;}
        chain.doFilter(req,res);
    }
}
