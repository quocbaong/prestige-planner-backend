package com.prestigeplanner.gateway.security;

import com.prestigeplanner.gateway.route.GatewayRouteProperties;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.NimbusReactiveJwtDecoder;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

@Component
public class JwtVerificationGlobalFilter implements GlobalFilter, Ordered {
    public static final String AUTHENTICATED_CLAIMS_ATTRIBUTE = JwtVerificationGlobalFilter.class.getName() + ".authenticatedClaims";
    private final ReactiveJwtDecoder jwtDecoder;
    public JwtVerificationGlobalFilter(GatewayRouteProperties properties) {
        NimbusReactiveJwtDecoder decoder = NimbusReactiveJwtDecoder.withJwkSetUri(properties.getJwt().getJwkSetUri()).build();
        decoder.setJwtValidator(JwtValidators.createDefaultWithIssuer(properties.getJwt().getIssuer()));
        this.jwtDecoder = decoder;
    }
    @Override public int getOrder() { return -90; }
    @Override public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        String authorization = exchange.getRequest().getHeaders().getFirst("Authorization");
        if (!StringUtils.hasText(authorization)) {
            return requiresAuthentication(exchange.getRequest().getPath().value())
                    ? reject(exchange, HttpStatus.UNAUTHORIZED, "Authentication required")
                    : chain.filter(exchange);
        }
        if (!authorization.startsWith("Bearer ")) return reject(exchange, HttpStatus.UNAUTHORIZED, "Invalid bearer token");
        String token = authorization.substring(7);
        return jwtDecoder.decode(token)
                .flatMap(jwt -> chain.filter(withAuthenticatedClaims(exchange, jwt)))
                .onErrorResume(ignored -> reject(exchange, HttpStatus.UNAUTHORIZED, "Invalid bearer token"));
    }
    static boolean requiresAuthentication(String path) {
        return path.startsWith("/api/v1/admin/")
                || path.startsWith("/api/v1/organizer/") || path.startsWith("/api/v1/attendee/")
                || path.equals("/api/v1/tickets/check-in")
                || path.matches("/api/v1/events/[^/]+/registrations(?:/.*)?");
    }
    private ServerWebExchange withAuthenticatedClaims(ServerWebExchange exchange, Object claims) {
        ServerWebExchange next = exchange.mutate().build();
        next.getAttributes().put(AUTHENTICATED_CLAIMS_ATTRIBUTE, claims);
        return next;
    }
    public static Mono<Void> reject(ServerWebExchange exchange, HttpStatus status, String message) {
        exchange.getResponse().setStatusCode(status); exchange.getResponse().getHeaders().setContentType(MediaType.APPLICATION_JSON);
        String correlationId = exchange.getRequest().getHeaders().getFirst("X-Correlation-Id");
        if (!StringUtils.hasText(correlationId)) correlationId = UUID.randomUUID().toString();
        exchange.getResponse().getHeaders().set("X-Correlation-Id", correlationId);
        String code = switch (status.value()) {
            case 400 -> "GATEWAY_INVALID_REQUEST";
            case 401 -> "AUTHENTICATION_REQUIRED";
            case 403 -> "GATEWAY_ACCESS_DENIED";
            case 413 -> "GATEWAY_PAYLOAD_TOO_LARGE";
            case 429 -> "GATEWAY_RATE_LIMITED";
            case 503 -> "GATEWAY_ROUTE_UNAVAILABLE";
            default -> "GATEWAY_REQUEST_FAILED";
        };
        byte[] body=("{\"code\":\"" + code + "\",\"message\":\"" + escape(message)
                + "\",\"correlationId\":\"" + escape(correlationId) + "\",\"details\":[]}")
                .getBytes(StandardCharsets.UTF_8);
        return exchange.getResponse().writeWith(Mono.just(exchange.getResponse().bufferFactory().wrap(body)));
    }

    private static String escape(String value) {
        return value == null ? "" : value.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
