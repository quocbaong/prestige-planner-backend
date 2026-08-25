package com.prestigeplanner.gateway.filter;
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

@Component
public class RequestSizeGlobalFilter implements GlobalFilter, Ordered {
    private final long maxBytes;

    public RequestSizeGlobalFilter(GatewayRouteProperties properties) {
        this.maxBytes = properties.getMaxRequestSizeBytes();
    }

    @Override
    public int getOrder() { return -70; }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        long contentLength = exchange.getRequest().getHeaders().getContentLength();
        if (contentLength > maxBytes) {
            return JwtVerificationGlobalFilter.reject(exchange, HttpStatus.PAYLOAD_TOO_LARGE,
                    "Request body exceeds gateway limit");
        }
        return chain.filter(exchange);
    }
}
