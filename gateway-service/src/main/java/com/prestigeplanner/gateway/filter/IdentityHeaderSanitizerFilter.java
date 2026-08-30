package com.prestigeplanner.gateway.filter;
import com.prestigeplanner.gateway.route.GatewayRouteProperties;
import com.prestigeplanner.gateway.filter.CorrelationIdFilter;
import com.prestigeplanner.gateway.security.JwtVerificationGlobalFilter;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.util.ArrayList;

@Component
@Order(-100)
public class IdentityHeaderSanitizerFilter implements GlobalFilter {
    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        ServerWebExchange sanitized = exchange.mutate().request(exchange.getRequest().mutate()
                .headers(this::removeClientIdentityHeaders)
                .build()).build();
        return chain.filter(sanitized);
    }

    private void removeClientIdentityHeaders(HttpHeaders headers) {
        for (String name : new ArrayList<>(headers.keySet())) {
            String lower = name.toLowerCase(java.util.Locale.ROOT);
            if (lower.startsWith("x-user-") || lower.startsWith("x-identity")
                    || lower.startsWith("x-authenticated-") || lower.equals("x-principal") || lower.equals("x-subject")) {
                headers.remove(name);
            }
        }
    }
}
