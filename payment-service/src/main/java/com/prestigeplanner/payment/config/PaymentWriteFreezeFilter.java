package com.prestigeplanner.payment.config;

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

/** Allows a route cutover/reconciliation to freeze Payment writes without disabling reads. */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class PaymentWriteFreezeFilter extends OncePerRequestFilter {
    private static final Set<String> MUTATING_METHODS = Set.of("POST", "PUT", "PATCH", "DELETE");
    private final boolean writesEnabled;

    public PaymentWriteFreezeFilter(
            @Value("${prestigeplanner.payment.writes-enabled:true}") boolean writesEnabled) {
        this.writesEnabled = writesEnabled;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (!writesEnabled
                && MUTATING_METHODS.contains(request.getMethod())
                && isPaymentWrite(request.getRequestURI())) {
            response.setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
            response.setContentType("application/json");
            response.getWriter().write(
                    "{\"code\":\"PHASE7_PAYMENT_WRITES_FROZEN\",\"message\":\"Payment writes are temporarily frozen\"}");
            return;
        }
        chain.doFilter(request, response);
    }

    private boolean isPaymentWrite(String path) {
        return path.startsWith("/api/v1/internal/payments/")
                || path.equals("/api/v1/organizer/finance/withdrawals")
                || path.startsWith("/api/v1/admin/finance/withdrawals/")
                || path.equals("/api/v1/admin/settings/payment");
    }
}
