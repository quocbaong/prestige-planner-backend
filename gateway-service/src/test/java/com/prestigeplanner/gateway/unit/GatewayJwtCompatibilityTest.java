package com.prestigeplanner.gateway.unit;
import com.prestigeplanner.gateway.GatewayServiceApplication;
import com.prestigeplanner.gateway.config.GatewayConfiguration;
import com.prestigeplanner.gateway.route.GatewayRouteProperties;
import com.prestigeplanner.gateway.controller.Phase6RouteUnavailableController;
import com.prestigeplanner.gateway.filter.*;
import com.prestigeplanner.gateway.ratelimit.RateLimitGlobalFilter;
import com.prestigeplanner.gateway.security.JwtVerificationGlobalFilter;

import io.jsonwebtoken.Jwts;
import org.junit.jupiter.api.Test;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;

import static io.jsonwebtoken.security.Keys.hmacShaKeyFor;
import static org.assertj.core.api.Assertions.assertThat;

class GatewayJwtCompatibilityTest {
    private static final String SECRET = "test-secret-key-minimum-32-characters-long";

    @Test
    void acceptsValidLegacyHmacTokenDuringCoexistence() {
        GatewayRouteProperties properties = new GatewayRouteProperties();
        properties.getJwt().setLegacySecret(SECRET);
        JwtVerificationGlobalFilter filter = new JwtVerificationGlobalFilter(properties);
        SecretKey key = hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8));
        String token = Jwts.builder().subject("legacy@example.test")
                .expiration(Date.from(Instant.now().plusSeconds(60))).signWith(key).compact();
        assertThat(filter.isValidLegacyToken(token)).isTrue();
    }

    @Test
    void rejectsExpiredOrTamperedLegacyToken() {
        GatewayRouteProperties properties = new GatewayRouteProperties();
        properties.getJwt().setLegacySecret(SECRET);
        JwtVerificationGlobalFilter filter = new JwtVerificationGlobalFilter(properties);
        SecretKey key = hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8));
        String expired = Jwts.builder().subject("legacy@example.test")
                .expiration(Date.from(Instant.now().minusSeconds(1))).signWith(key).compact();
        assertThat(filter.isValidLegacyToken(expired)).isFalse();
        assertThat(filter.isValidLegacyToken(expired + "tampered")).isFalse();
    }
}