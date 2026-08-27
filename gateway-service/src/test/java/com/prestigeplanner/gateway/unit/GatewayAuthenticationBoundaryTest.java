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
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.assertj.core.api.Assertions.assertThat;

class GatewayAuthenticationBoundaryTest {
    @Test void protectedRouteWithoutTokenIs401AndNotForwarded() {
        JwtVerificationGlobalFilter filter=new JwtVerificationGlobalFilter(new GatewayRouteProperties());
        MockServerWebExchange exchange=MockServerWebExchange.from(MockServerHttpRequest.get("/api/v1/attendee/registrations").build());
        AtomicBoolean forwarded=new AtomicBoolean();
        filter.filter(exchange,next->{forwarded.set(true);return Mono.empty();}).block();
        assertThat(exchange.getResponse().getStatusCode().value()).isEqualTo(401);
        assertThat(forwarded).isFalse();
        String body = exchange.getResponse().getBodyAsString().block();
        assertThat(body).contains("\"code\":\"AUTHENTICATION_REQUIRED\"")
                .contains("\"correlationId\":")
                .contains("\"details\":[]");
    }
    @Test void publicRouteWithoutTokenRemainsForwardable() {
        JwtVerificationGlobalFilter filter=new JwtVerificationGlobalFilter(new GatewayRouteProperties());
        ServerWebExchange exchange=MockServerWebExchange.from(MockServerHttpRequest.get("/api/v1/events/public-slug").build());
        AtomicBoolean forwarded=new AtomicBoolean();
        filter.filter(exchange,next->{forwarded.set(true);return Mono.empty();}).block();
        assertThat(forwarded).isTrue();
        assertThat(exchange.getResponse().getStatusCode()).isNull();
    }
    @Test void adminSettingRouteWithoutTokenIs401AndNotForwarded() {
        JwtVerificationGlobalFilter filter=new JwtVerificationGlobalFilter(new GatewayRouteProperties());
        ServerWebExchange exchange=MockServerWebExchange.from(MockServerHttpRequest.get("/api/v1/admin/settings/security").build());
        AtomicBoolean forwarded=new AtomicBoolean();
        filter.filter(exchange,next->{forwarded.set(true);return Mono.empty();}).block();
        assertThat(exchange.getResponse().getStatusCode().value()).isEqualTo(401);
        assertThat(forwarded).isFalse();
    }
}
