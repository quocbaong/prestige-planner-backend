package com.prestigeplanner.gateway.ratelimit;
import com.prestigeplanner.gateway.route.GatewayRouteProperties;
import com.prestigeplanner.gateway.filter.CorrelationIdFilter;
import com.prestigeplanner.gateway.security.JwtVerificationGlobalFilter;

import org.springframework.core.Ordered;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.time.Instant;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class RateLimitGlobalFilter implements GlobalFilter, Ordered {
    private final GatewayRouteProperties.RateLimit configuration;
    private final ConcurrentHashMap<String, Window> windows = new ConcurrentHashMap<>();

    public RateLimitGlobalFilter(GatewayRouteProperties properties) {
        this.configuration = properties.getRateLimit();
    }

    @Override
    public int getOrder() { return -60; }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        if (!configuration.isEnabled() || exchange.getRequest().getMethod() == null
                || exchange.getRequest().getPath().value().startsWith("/actuator/")) {
            return chain.filter(exchange);
        }
        String key = exchange.getRequest().getRemoteAddress() == null
                ? "unknown"
                : exchange.getRequest().getRemoteAddress().getAddress().getHostAddress();
        long now = Instant.now().getEpochSecond();
        Window window = windows.compute(key, (ignored, current) -> {
            if (current == null || now - current.startedAt >= 60) return new Window(now, 1);
            return new Window(current.startedAt, current.count + 1);
        });
        exchange.getResponse().getHeaders().set("X-RateLimit-Limit", String.valueOf(configuration.getRequestsPerMinute()));
        exchange.getResponse().getHeaders().set("X-RateLimit-Remaining",
                String.valueOf(Math.max(0, configuration.getRequestsPerMinute() - window.count)));
        if (window.count > configuration.getRequestsPerMinute()) {
            exchange.getResponse().getHeaders().set("Retry-After", "60");
            return JwtVerificationGlobalFilter.reject(exchange, HttpStatus.TOO_MANY_REQUESTS,
                    "Rate limit exceeded");
        }
        return chain.filter(exchange);
    }

    private record Window(long startedAt, int count) { }
}
