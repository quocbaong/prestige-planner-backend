package com.prestigeplanner.event.config;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.web.filter.OncePerRequestFilter;

/** Validates a separate grant and checks its authorization on each personal read. */
public final class AiReadGrantFilter extends OncePerRequestFilter {
    public static final String SUBJECT = AiReadGrantFilter.class.getName() + ".subject";
    private final NimbusJwtDecoder decoder;
    private final ObjectMapper mapper;
    private final String authUrl;
    private final String secret;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    private String token;
    private Instant refreshAt = Instant.EPOCH;

    AiReadGrantFilter(String jwks, String issuer, String authUrl, String secret, ObjectMapper mapper) {
        this.mapper = mapper;
        this.authUrl = authUrl;
        this.secret = secret;
        decoder = NimbusJwtDecoder.withJwkSetUri(jwks).build();
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(JwtValidators.createDefaultWithIssuer(issuer)));
    }

    @Override protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (request.getRequestURI().equals("/api/v1/internal/ai-read/event-access-decisions")) {
            chain.doFilter(request, response);
            return;
        }
        try {
            var authentication = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
            if (!(authentication instanceof org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken service)
                    || !List.of("event-service").equals(service.getToken().getAudience())
                    || service.getToken().getExpiresAt() == null || !Instant.now().isBefore(service.getToken().getExpiresAt()))
                throw new IllegalArgumentException();
            String raw = request.getHeader("X-AI-Execution-Grant");
            if (raw == null || raw.isBlank()) throw new IllegalArgumentException();
            Jwt grant = decoder.decode(raw);
            List<String> scopes = grant.getClaimAsStringList("scopes");
            if (!"delegated_access".equals(grant.getClaimAsString("typ"))
                    || !"ai-service".equals(grant.getClaimAsString("act"))
                    || !List.of("event-service").equals(grant.getAudience())
                    || scopes == null || !scopes.contains("event:read")
                    || blank(grant.getSubject()) || blank(grant.getClaimAsString("run_id"))
                    || blank(grant.getClaimAsString("authorization_ref")) || blank(grant.getId()) || grant.getExpiresAt() == null
                    || !Instant.now().isBefore(grant.getExpiresAt())
                    || !active(grant.getClaimAsString("authorization_ref"), grant.getSubject())) {
                throw new IllegalArgumentException();
            }
            request.setAttribute(SUBJECT, grant.getSubject());
        } catch (Exception e) {
            SecurityErrorResponse.write(mapper, request, response, HttpStatus.UNAUTHORIZED,
                    "AUTHENTICATION_REQUIRED", "Authentication required");
            return;
        }
        chain.doFilter(request, response);
    }
    private static boolean blank(String value) { return value == null || value.isBlank(); }
    private boolean active(String ref, String subject) throws Exception {
        if (blank(authUrl) || blank(secret)) return false;
        HttpRequest request = HttpRequest.newBuilder(URI.create(authUrl + "/api/v1/internal/ai-authorizations/introspect"))
                .timeout(Duration.ofSeconds(2)).header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + token())
                .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(Map.of("authorizationRef", ref)))).build();
        HttpResponse<String> result = client.send(request, HttpResponse.BodyHandlers.ofString());
        if (result.statusCode() != 200) return false;
        JsonNode body = mapper.readTree(result.body());
        return body.path("active").isBoolean() && body.path("active").booleanValue()
                && body.path("subjectRef").isTextual() && subject.equals(body.path("subjectRef").textValue())
                && body.path("accessVersion").isIntegralNumber() && body.path("expiresAt").isTextual()
                && Instant.parse(body.path("expiresAt").textValue()).isAfter(Instant.now());
    }
    private synchronized String token() throws Exception {
        if (token != null && Instant.now().isBefore(refreshAt)) return token;
        Instant now = Instant.now();
        HttpRequest request = HttpRequest.newBuilder(URI.create(authUrl + "/api/v1/internal/service-tokens"))
                .timeout(Duration.ofSeconds(2)).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(Map.of(
                        "grant_type", "client_credentials", "client_id", "event-service", "client_secret", secret,
                        "audience", "auth-service", "scope", "auth:ai-authorization:introspect")))).build();
        HttpResponse<String> result = client.send(request, HttpResponse.BodyHandlers.ofString());
        if (result.statusCode() != 200) throw new IllegalStateException();
        JsonNode body = mapper.readTree(result.body());
        String value = body.path("access_token").asText("");
        long expires = body.path("expires_in").asLong(0);
        if (blank(value) || expires <= 0 || !"Bearer".equals(body.path("token_type").asText())) throw new IllegalStateException();
        token = value;
        refreshAt = now.plusSeconds(Math.max(0, expires - 30));
        return token;
    }
}
