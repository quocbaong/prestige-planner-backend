package com.prestigeplanner.gateway.unit;
import com.prestigeplanner.gateway.GatewayServiceApplication;
import com.prestigeplanner.gateway.config.GatewayConfiguration;
import com.prestigeplanner.gateway.route.GatewayRouteProperties;
import com.prestigeplanner.gateway.controller.Phase6RouteUnavailableController;
import com.prestigeplanner.gateway.filter.*;
import com.prestigeplanner.gateway.ratelimit.RateLimitGlobalFilter;
import com.prestigeplanner.gateway.security.JwtVerificationGlobalFilter;

import org.junit.jupiter.api.Test;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class GatewayIdentityPropagationTest {
    @Test
    void propagatesValidatedCurrentAccessTokenClaimsToOrderHeaders() {
        UUID attendeeId = UUID.randomUUID();
        Jwt accessToken = Jwt.withTokenValue("validated-rsa-access-token")
                .header("alg", "RS256")
                .subject("attendee@example.com")
                .claim("userId", attendeeId.toString())
                .claim("fullName", "Alice")
                .claim("role", "ATTENDEE")
                .claim("typ", "access")
                .build();
        ServerWebExchange exchange = MockServerWebExchange.from(
                        MockServerHttpRequest.get("/api/v1/events/{id}/registrations/register", UUID.randomUUID())
                                .header("X-User-Id", "client-controlled-id")
                                .build())
                ;
        exchange.getAttributes().put(JwtVerificationGlobalFilter.AUTHENTICATED_CLAIMS_ATTRIBUTE, accessToken);
        AtomicReference<ServerWebExchange> forwarded = new AtomicReference<>();

        new IdentityPropagationGlobalFilter().filter(exchange, next -> {
            forwarded.set(next);
            return Mono.empty();
        }).block();

        assertThat(forwarded.get().getRequest().getHeaders().getFirst("X-User-Id"))
                .isEqualTo(attendeeId.toString());
        assertThat(forwarded.get().getRequest().getHeaders().getFirst("X-User-Email"))
                .isEqualTo("attendee@example.com");
        assertThat(forwarded.get().getRequest().getHeaders().getFirst("X-User-Name"))
                .isEqualTo("Alice");
        assertThat(forwarded.get().getRequest().getHeaders().getFirst("X-User-Role")).isEqualTo("ATTENDEE");
        assertThat(forwarded.get().getRequest().getHeaders().getFirst("X-Subject")).isEqualTo("attendee@example.com");
    }

    @Test
    void doesNotTrustAuthorizationHeaderWithoutVerifierAttribute() {
        ServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/v1/attendee/registrations")
                        .header("Authorization", "Bearer unverified-token")
                        .build());
        AtomicReference<ServerWebExchange> forwarded = new AtomicReference<>();

        new IdentityPropagationGlobalFilter().filter(exchange, next -> {
            forwarded.set(next);
            return Mono.empty();
        }).block();

        assertThat(forwarded.get().getRequest().getHeaders().getFirst("X-User-Id")).isNull();
    }
}
