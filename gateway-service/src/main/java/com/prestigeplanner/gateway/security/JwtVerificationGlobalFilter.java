package com.prestigeplanner.gateway.security;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.gateway.route.GatewayRouteProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.NimbusReactiveJwtDecoder;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeoutException;

@Component
public class JwtVerificationGlobalFilter implements GlobalFilter, Ordered {
    public static final String AUTHENTICATED_CLAIMS_ATTRIBUTE = JwtVerificationGlobalFilter.class.getName() + ".authenticatedClaims";
    private static final Logger log = LoggerFactory.getLogger(JwtVerificationGlobalFilter.class);
    private static final ObjectMapper json = new ObjectMapper();
    private final ReactiveJwtDecoder jwtDecoder;
    @Autowired
    public JwtVerificationGlobalFilter(GatewayRouteProperties properties) {
        this(decoderFor(properties));
    }
    /** Injects the decoder directly, so a test can stage verification failures the network cannot. */
    public JwtVerificationGlobalFilter(ReactiveJwtDecoder jwtDecoder) {
        this.jwtDecoder = jwtDecoder;
    }
    private static ReactiveJwtDecoder decoderFor(GatewayRouteProperties properties) {
        NimbusReactiveJwtDecoder decoder = NimbusReactiveJwtDecoder.withJwkSetUri(properties.getJwt().getJwkSetUri()).build();
        decoder.setJwtValidator(JwtValidators.createDefaultWithIssuer(properties.getJwt().getIssuer()));
        return decoder;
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
        // Only verification sits under the error handler: chain.filter is subscribed after it, so a failure
        // further down the pipeline keeps its own status instead of being rewritten as an authentication error.
        return Mono.defer(() -> jwtDecoder.decode(token))
                .onErrorResume(error -> rejectVerificationFailure(exchange, error))
                .flatMap(jwt -> "access".equals(jwt.getClaims().get("typ"))
                        ? chain.filter(withAuthenticatedClaims(exchange, jwt))
                        : reject(exchange, HttpStatus.UNAUTHORIZED, "Invalid bearer token"));
    }

    /**
     * A token the validator rejected is the caller's problem (401). A JWKS fetch that never reached
     * auth-service is ours (503): answering 401 sends whoever debugs the incident after the token instead of
     * after the outage, and tells the client to log in again for nothing. Anything unclassifiable counts as
     * ours too. Emits empty because the rejection response has already been written.
     */
    private Mono<Jwt> rejectVerificationFailure(ServerWebExchange exchange, Throwable error) {
        if (isRejectedToken(error)) {
            return reject(exchange, HttpStatus.UNAUTHORIZED, "Invalid bearer token").then(Mono.empty());
        }
        log.warn("JWT verification could not reach the JWKS endpoint; answering 503", error);
        return reject(exchange, HttpStatus.SERVICE_UNAVAILABLE, "GATEWAY_AUTH_UNAVAILABLE", "Authentication service unavailable")
                .then(Mono.empty());
    }

    private static boolean isRejectedToken(Throwable error) {
        // Rejecting the token is the library's verdict; a connection failure or a timeout underneath it means
        // the JWKS endpoint was unreachable, which is not the caller's fault.
        if (hasCause(error, IOException.class) || hasCause(error, TimeoutException.class)) return false;
        return hasCause(error, JwtException.class);
    }

    private static boolean hasCause(Throwable error, Class<? extends Throwable> type) {
        for (Throwable current = error; current != null; current = current.getCause()) {
            if (type.isInstance(current)) return true;
        }
        return false;
    }

    static boolean requiresAuthentication(String path) {
        boolean chatSocket = path.equals("/api/v1/chat/socket") || path.startsWith("/api/v1/chat/socket/");
        return path.startsWith("/api/v1/admin/")
                || ((path.equals("/api/v1/chat") || path.startsWith("/api/v1/chat/")) && !chatSocket)
                || path.startsWith("/api/v1/organizer/") || path.startsWith("/api/v1/attendee/")
                || path.equals("/api/v1/tickets/check-in")
                || path.startsWith("/api/v1/live-events/")
                || path.matches("/api/v1/events/[^/]+/registrations(?:/.*)?");
    }
    private ServerWebExchange withAuthenticatedClaims(ServerWebExchange exchange, Object claims) {
        ServerWebExchange next = exchange.mutate().build();
        next.getAttributes().put(AUTHENTICATED_CLAIMS_ATTRIBUTE, claims);
        return next;
    }
    public static Mono<Void> reject(ServerWebExchange exchange, HttpStatus status, String message) {
        return reject(exchange, status, codeFor(status), message);
    }
    public static Mono<Void> reject(ServerWebExchange exchange, HttpStatus status, String code, String message) {
        exchange.getResponse().setStatusCode(status); exchange.getResponse().getHeaders().setContentType(MediaType.APPLICATION_JSON);
        String correlationId = exchange.getRequest().getHeaders().getFirst("X-Correlation-Id");
        if (!StringUtils.hasText(correlationId)) correlationId = UUID.randomUUID().toString();
        exchange.getResponse().getHeaders().set("X-Correlation-Id", correlationId);
        byte[] body = envelope(code, message, correlationId);
        return exchange.getResponse().writeWith(Mono.just(exchange.getResponse().bufferFactory().wrap(body)));
    }

    /**
     * Serializing through Jackson is what keeps the body parseable for any code or message: the hand-rolled
     * string builder it replaces had to quote and escape every value itself, and any miss there shipped a
     * response no client could read.
     */
    private static byte[] envelope(String code, String message, String correlationId) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("code", code);
        fields.put("message", message);
        fields.put("correlationId", correlationId);
        fields.put("details", List.of());
        try {
            return json.writeValueAsBytes(fields);
        } catch (JsonProcessingException brokenMapper) {
            // Four String fields cannot fail to serialize unless the mapper itself is misconfigured, and that
            // is our failure, not the caller's: throwing keeps it a 5xx instead of dressing it up as their 4xx.
            throw new IllegalStateException("Could not serialize the gateway error envelope", brokenMapper);
        }
    }

    private static String codeFor(HttpStatus status) {
        return switch (status.value()) {
            case 400 -> "GATEWAY_INVALID_REQUEST";
            case 401 -> "AUTHENTICATION_REQUIRED";
            case 403 -> "GATEWAY_ACCESS_DENIED";
            case 413 -> "GATEWAY_PAYLOAD_TOO_LARGE";
            case 429 -> "GATEWAY_RATE_LIMITED";
            case 503 -> "GATEWAY_ROUTE_UNAVAILABLE";
            default -> "GATEWAY_REQUEST_FAILED";
        };
    }
}
