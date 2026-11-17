package com.prestigeplanner.gateway.security;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
public class PublicBoundaryWebFilter implements WebFilter {
    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        String path = exchange.getRequest().getPath().value();
        if (path.startsWith("/internal/") || path.startsWith("/api/v1/internal/")) {
            return JwtVerificationGlobalFilter.reject(exchange, HttpStatus.NOT_FOUND,
                    "RESOURCE_NOT_FOUND", "Resource not found");
        }
        ServerWebExchange sanitized = exchange.mutate().request(exchange.getRequest().mutate()
                .headers(headers -> headers.remove("X-AI-Execution-Grant"))
                .build()).build();
        return chain.filter(sanitized);
    }
}
