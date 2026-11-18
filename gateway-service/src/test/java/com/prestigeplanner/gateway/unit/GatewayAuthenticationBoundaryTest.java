package com.prestigeplanner.gateway.unit;
import com.prestigeplanner.gateway.route.GatewayRouteProperties;

import com.prestigeplanner.gateway.security.JwtVerificationGlobalFilter;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import java.net.ConnectException;
import java.time.Instant;
import java.util.Date;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GatewayAuthenticationBoundaryTest {
    private static final String PROTECTED_PATH = "/api/v1/attendee/registrations";
    // Nothing listens on port 1, so a JWKS fetch here fails the way an auth-service outage fails.
    private static final String DEAD_JWKS_URI = "http://127.0.0.1:1/.well-known/jwks.json";

    @Test void chatEndpointsRequireAuthentication() {
        JwtVerificationGlobalFilter filter = new JwtVerificationGlobalFilter(new GatewayRouteProperties());
        for (String path : new String[]{"/api/v1/chat", "/api/v1/chat/health", "/api/v1/chat/ready",
                "/api/v1/chat/socket-other"}) {
            MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get(path).build());
            AtomicBoolean forwarded = new AtomicBoolean();
            filter.filter(exchange, next -> { forwarded.set(true); return Mono.empty(); }).block();
            assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
            assertThat(forwarded).isFalse();
        }
    }

    @Test void chatWebsocketPathsWithoutBearerAreForwardedToChatForAuthentication() {
        JwtVerificationGlobalFilter filter = new JwtVerificationGlobalFilter(new GatewayRouteProperties());
        for (String path : new String[]{"/api/v1/chat/socket", "/api/v1/chat/socket/", "/api/v1/chat/socket/handshake"}) {
            MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get(path).build());
            AtomicBoolean forwarded = new AtomicBoolean();
            filter.filter(exchange, next -> { forwarded.set(true); return Mono.empty(); }).block();
            assertThat(forwarded).as(path).isTrue();
            assertThat(exchange.getResponse().getStatusCode()).as(path).isNull();
        }
    }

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

    /** Chặng 6: the gateway verifies no signature of its own, so a webhook must reach payment-service unauthorised. */
    @Test void paymentWebhookWithoutTokenIsForwarded() {
        JwtVerificationGlobalFilter filter=new JwtVerificationGlobalFilter(new GatewayRouteProperties());
        ServerWebExchange exchange=MockServerWebExchange.from(MockServerHttpRequest.post("/api/v1/payments/webhooks/PAYOS").build());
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

    @Test void malformedTokenIs401AndNotForwarded() {
        MockServerWebExchange exchange = exchangeWithToken("not-a-jwt");
        assertRejected(new JwtVerificationGlobalFilter(deadJwksProperties()), exchange, HttpStatus.UNAUTHORIZED);
        assertThat(responseBody(exchange)).contains("\"code\":\"AUTHENTICATION_REQUIRED\"");
    }

    @Test void unreachableJwksEndpointIs503Not401() throws Exception {
        // Real decoder against a closed port: proves the JWT library's JWKS failure reaches our classifier as
        // infrastructure, not as a rejected token. Nothing is stubbed here on purpose.
        MockServerWebExchange exchange = exchangeWithToken(signedToken());
        assertRejected(new JwtVerificationGlobalFilter(deadJwksProperties()), exchange, HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(responseBody(exchange)).contains("\"code\":\"GATEWAY_AUTH_UNAVAILABLE\"").contains("\"details\":[]");
    }

    @Test void connectionFailureUnderneathTheVerifierIs503() {
        assertInfrastructureFailure(new JwtException("An error occurred while attempting to decode the Jwt",
                new ConnectException("Connection refused")));
    }

    @Test void timeoutUnderneathTheVerifierIs503() {
        assertInfrastructureFailure(new JwtException("An error occurred while attempting to decode the Jwt",
                new TimeoutException("JWKS read timed out")));
    }

    @Test void unclassifiableVerificationFailureIsNotBlamedOnTheCaller() {
        assertInfrastructureFailure(new IllegalStateException("no idea what happened"));
    }

    @Test void downstreamFailureAfterVerificationIsNotRewrittenAsUnauthorized() {
        Jwt verified = Jwt.withTokenValue("verified-token").header("alg", "RS256")
                .subject("attendee@example.com").claim("role", "ATTENDEE").claim("typ", "access").build();
        MockServerWebExchange exchange = exchangeWithToken("anything");
        RuntimeException downstream = new RuntimeException("order-service is down");
        assertThatThrownBy(() -> new JwtVerificationGlobalFilter(decoderReturning(verified))
                .filter(exchange, next -> Mono.error(downstream)).block())
                .hasMessageContaining("order-service is down");
        assertThat(exchange.getResponse().getStatusCode()).isNull();
    }

    @Test void rejectionBodyStaysValidJsonForCharactersThatWouldBreakIt() throws Exception {
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get(PROTECTED_PATH).build());
        String code = "CODE\"with\\slashes";
        String message = "line\nbreak \"quoted\" \\ backslash\ttab";
        JwtVerificationGlobalFilter.reject(exchange, HttpStatus.SERVICE_UNAVAILABLE, code, message).block();
        String body = responseBody(exchange);
        // Reading the body back is the real proof: it fails if any value was concatenated in unescaped.
        JsonNode envelope = new ObjectMapper().readTree(body);
        assertThat(body).doesNotContain("\n").doesNotContain("\t");
        assertThat(envelope.size()).isEqualTo(4);
        assertThat(envelope.path("code").asText()).isEqualTo(code);
        assertThat(envelope.path("message").asText()).isEqualTo(message);
        assertThat(envelope.path("details").isArray()).isTrue();
    }

    private static void assertInfrastructureFailure(Throwable failure) {
        MockServerWebExchange exchange = exchangeWithToken("anything");
        assertRejected(new JwtVerificationGlobalFilter(decoderFailingWith(failure)), exchange, HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(responseBody(exchange)).contains("\"code\":\"GATEWAY_AUTH_UNAVAILABLE\"");
    }

    private static void assertRejected(JwtVerificationGlobalFilter filter, MockServerWebExchange exchange, HttpStatus status) {
        AtomicBoolean forwarded = new AtomicBoolean();
        filter.filter(exchange, next -> { forwarded.set(true); return Mono.empty(); }).block();
        assertThat(forwarded).isFalse();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(status);
    }

    private static MockServerWebExchange exchangeWithToken(String token) {
        return MockServerWebExchange.from(MockServerHttpRequest.get(PROTECTED_PATH)
                .header("Authorization", "Bearer " + token).build());
    }

    private static String responseBody(MockServerWebExchange exchange) {
        return exchange.getResponse().getBodyAsString().block();
    }

    private static GatewayRouteProperties deadJwksProperties() {
        GatewayRouteProperties properties = new GatewayRouteProperties();
        properties.getJwt().setJwkSetUri(DEAD_JWKS_URI);
        return properties;
    }

    private static ReactiveJwtDecoder decoderFailingWith(Throwable failure) {
        return new ReactiveJwtDecoder() {
            @Override public Mono<Jwt> decode(String token) { return Mono.error(failure); }
        };
    }

    private static ReactiveJwtDecoder decoderReturning(Jwt jwt) {
        return new ReactiveJwtDecoder() {
            @Override public Mono<Jwt> decode(String token) { return Mono.just(jwt); }
        };
    }

    private static String signedToken() throws Exception {
        RSAKey key = new RSAKeyGenerator(2048).keyID("probe").generate();
        SignedJWT token = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("probe").build(),
                new JWTClaimsSet.Builder().issuer("http://localhost:8081").subject("probe")
                        .expirationTime(Date.from(Instant.now().plusSeconds(300))).build());
        token.sign(new RSASSASigner(key));
        return token.serialize();
    }
}
