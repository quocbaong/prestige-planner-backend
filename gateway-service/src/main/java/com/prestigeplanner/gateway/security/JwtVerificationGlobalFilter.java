package com.prestigeplanner.gateway.security;
import com.prestigeplanner.gateway.route.GatewayRouteProperties;
import com.prestigeplanner.gateway.filter.CorrelationIdFilter;
import com.prestigeplanner.gateway.security.JwtVerificationGlobalFilter;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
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
import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;

@Component
public class JwtVerificationGlobalFilter implements GlobalFilter, Ordered {
    public static final String AUTHENTICATED_CLAIMS_ATTRIBUTE = JwtVerificationGlobalFilter.class.getName() + ".authenticatedClaims";
    private final ReactiveJwtDecoder jwtDecoder;
    private final SecretKey legacySigningKey;
    private final boolean acceptLegacyHmac;
    public JwtVerificationGlobalFilter(GatewayRouteProperties properties) {
        NimbusReactiveJwtDecoder decoder = NimbusReactiveJwtDecoder.withJwkSetUri(properties.getJwt().getJwkSetUri()).build();
        decoder.setJwtValidator(JwtValidators.createDefaultWithIssuer(properties.getJwt().getIssuer()));
        this.jwtDecoder = decoder;
        this.acceptLegacyHmac = properties.getJwt().isAcceptLegacyHmac();
        this.legacySigningKey = Keys.hmacShaKeyFor(properties.getJwt().getLegacySecret().getBytes(StandardCharsets.UTF_8));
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
                .onErrorResume(ignored -> acceptLegacyHmac && isValidLegacyToken(token)
                        ? chain.filter(withAuthenticatedClaims(exchange, legacyClaims(token)))
                        : reject(exchange, HttpStatus.UNAUTHORIZED, "Invalid bearer token"));
    }
    static boolean requiresAuthentication(String path) {
        return path.startsWith("/api/v1/organizer/") || path.startsWith("/api/v1/attendee/")
                || path.equals("/api/v1/tickets/check-in")
                || path.matches("/api/v1/events/[^/]+/registrations(?:/.*)?");
    }
    private ServerWebExchange withAuthenticatedClaims(ServerWebExchange exchange, Object claims) {
        ServerWebExchange next = exchange.mutate().build();
        next.getAttributes().put(AUTHENTICATED_CLAIMS_ATTRIBUTE, claims);
        return next;
    }
    private Claims legacyClaims(String token) { return Jwts.parser().verifyWith(legacySigningKey).build().parseSignedClaims(token).getPayload(); }
    public boolean isValidLegacyToken(String token) { try { Jwts.parser().verifyWith(legacySigningKey).build().parseSignedClaims(token); return true; } catch (RuntimeException ignored) { return false; } }
    public static Mono<Void> reject(ServerWebExchange exchange, HttpStatus status, String message) {
        exchange.getResponse().setStatusCode(status); exchange.getResponse().getHeaders().setContentType(MediaType.APPLICATION_JSON);
        byte[] body=("{\"code\":"+status.value()+",\"message\":\""+message+"\"}").getBytes(StandardCharsets.UTF_8);
        return exchange.getResponse().writeWith(Mono.just(exchange.getResponse().bufferFactory().wrap(body)));
    }
}
