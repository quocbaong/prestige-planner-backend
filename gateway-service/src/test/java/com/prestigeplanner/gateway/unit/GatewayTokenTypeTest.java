package com.prestigeplanner.gateway.unit;

import com.prestigeplanner.gateway.security.JwtVerificationGlobalFilter;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.security.oauth2.jwt.Jwt;
import reactor.core.publisher.Mono;

import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class GatewayTokenTypeTest {
    @Test
    void onlyAccessTokensPassOnProtectedAndPublicPaths() {
        for (String path : new String[]{"/api/v1/attendee/registrations", "/api/v1/events"}) {
            for (String type : new String[]{"access", "service", "delegated_access", "missing"}) {
                Jwt.Builder builder = Jwt.withTokenValue("token").header("alg", "RS256").subject("user");
                if (!type.equals("missing")) builder.claim("typ", type);
                Jwt jwt = builder.build();
                JwtVerificationGlobalFilter filter = new JwtVerificationGlobalFilter(token -> Mono.just(jwt));
                MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get(path)
                        .header("Authorization", "Bearer token").build());
                AtomicReference<Jwt> forwarded = new AtomicReference<>();
                filter.filter(exchange, next -> {
                    assertThat(next.getRequest().getHeaders().getFirst("Authorization")).isEqualTo("Bearer token");
                    forwarded.set(next.getAttribute(JwtVerificationGlobalFilter.AUTHENTICATED_CLAIMS_ATTRIBUTE));
                    return Mono.empty();
                }).block();
                if (type.equals("access")) {
                    assertThat(forwarded.get()).isSameAs(jwt);
                    assertThat(exchange.getResponse().getStatusCode()).isNull();
                } else {
                    assertThat(forwarded.get()).isNull();
                    assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
                    assertThat(exchange.getResponse().getBodyAsString().block())
                            .contains("\"code\":\"AUTHENTICATION_REQUIRED\"");
                }
            }
        }
    }
}
