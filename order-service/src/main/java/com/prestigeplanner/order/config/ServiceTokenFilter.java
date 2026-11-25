package com.prestigeplanner.order.config;

import com.prestigeplanner.order.dto.request.*;
import com.prestigeplanner.order.dto.response.*;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

@Component
public class ServiceTokenFilter extends OncePerRequestFilter {
    private final byte[] expected;

    ServiceTokenFilter(
            @Value("${prestigeplanner.order.ticket-compatibility-token:local-ticket-token}")
                    String token) {
        expected = token.getBytes(StandardCharsets.UTF_8);
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (!request.getRequestURI().startsWith("/api/v1/internal/")
                || request.getRequestURI().startsWith("/api/v1/internal/ai-read/")) {
            chain.doFilter(request, response);
            return;
        }
        String actual = request.getHeader("X-Service-Token");
        if (actual == null
                || !MessageDigest.isEqual(expected, actual.getBytes(StandardCharsets.UTF_8))) {
            response.sendError(403, "Invalid service credential");
            return;
        }
        chain.doFilter(request, response);
    }
}
