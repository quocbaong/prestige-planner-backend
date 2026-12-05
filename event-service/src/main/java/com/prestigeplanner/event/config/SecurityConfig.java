package com.prestigeplanner.event.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.event.dto.request.*;
import com.prestigeplanner.event.dto.response.*;

import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.http.HttpStatus;

import java.util.ArrayList;
import java.util.Locale;

@Configuration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class SecurityConfig {
    @Bean
    JwtDecoder jwtDecoder(
            @Value("${spring.security.oauth2.resourceserver.jwt.jwk-set-uri}") String jwkSetUri,
            @Value("${spring.security.oauth2.resourceserver.jwt.issuer-uri}") String issuer) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(jwkSetUri).build();
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                JwtValidators.createDefaultWithIssuer(issuer), new AccessTokenTypeValidator()));
        return decoder;
    }

    @Bean
    JwtAuthenticationConverter jwtAuthenticationConverter() {
        JwtGrantedAuthoritiesConverter scopes = new JwtGrantedAuthoritiesConverter();
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(
                jwt -> {
                    var authorities = new ArrayList<GrantedAuthority>(scopes.convert(jwt));
                    String role = jwt.getClaimAsString("role");
                    if (role != null && !role.isBlank()) {
                        authorities.add(
                                new SimpleGrantedAuthority(
                                        "ROLE_" + role.toUpperCase(Locale.ROOT)));
                    }
                    return authorities;
                });
        return converter;
    }

    @Bean
    @org.springframework.core.annotation.Order(1)
    SecurityFilterChain aiReadSecurity(HttpSecurity http, ObjectMapper mapper,
            @Value("${spring.security.oauth2.resourceserver.jwt.jwk-set-uri}") String jwks,
            @Value("${spring.security.oauth2.resourceserver.jwt.issuer-uri}") String issuer,
            @Value("${prestigeplanner.event.service-audience:event-service}") String audience,
            @Value("${prestigeplanner.event.auth-internal-url:}") String authUrl,
            @Value("${prestigeplanner.event.service-client-secret:}") String secret) throws Exception {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(jwks).build();
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                JwtValidators.createDefaultWithIssuer(issuer), jwt -> {
                    boolean valid = "service".equals(jwt.getClaimAsString("typ"))
                            && "ai-service".equals(jwt.getSubject()) && jwt.hasClaim("scope")
                            && jwt.getAudience() != null && jwt.getAudience().contains(audience);
                    return valid ? org.springframework.security.oauth2.core.OAuth2TokenValidatorResult.success()
                            : org.springframework.security.oauth2.core.OAuth2TokenValidatorResult.failure(
                                    new org.springframework.security.oauth2.core.OAuth2Error("invalid_token"));
                }));
        return http.securityMatcher("/api/v1/internal/ai-read/**")
                .csrf(csrf -> csrf.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(org.springframework.http.HttpMethod.POST,
                                "/api/v1/internal/ai-read/event-access-decisions")
                        .hasAuthority("SCOPE_event:access-decision")
                        .requestMatchers(org.springframework.http.HttpMethod.POST, "/api/v1/internal/ai-read/events/search", "/api/v1/internal/ai-read/events/*").hasAuthority("SCOPE_event:ai-read")
                        .anyRequest().denyAll())
                .oauth2ResourceServer(oauth -> oauth
                        .authenticationEntryPoint((request, response, exception) ->
                                SecurityErrorResponse.write(mapper, request, response, HttpStatus.UNAUTHORIZED,
                                        "AUTHENTICATION_REQUIRED", "Authentication required"))
                        .jwt(jwt -> jwt.decoder(decoder)))
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((request, response, exception) ->
                                SecurityErrorResponse.write(mapper, request, response, HttpStatus.UNAUTHORIZED,
                                        "AUTHENTICATION_REQUIRED", "Authentication required"))
                        .accessDeniedHandler((request, response, exception) ->
                                SecurityErrorResponse.write(mapper, request, response, HttpStatus.FORBIDDEN,
                                        "EVENT_ACCESS_DENIED", "Access denied")))
                .addFilterAfter(new AiReadGrantFilter(jwks, issuer, authUrl, secret, mapper),
                        org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter.class)
                .build();
    }

    @Bean
    SecurityFilterChain security(
            HttpSecurity http, JwtAuthenticationConverter jwtAuthenticationConverter,
            ObjectMapper objectMapper)
            throws Exception {
        return http.csrf(csrf -> csrf.disable())
                .sessionManagement(
                        session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(
                        auth ->
                                auth.requestMatchers(
                                                "/actuator/health/**",
                                                "/actuator/prometheus",
                                                "/api/v1/events/**",
                                                "/api/v1/invitations/**",
                                                "/api/v1/internal/**")
                                        .permitAll()
                                        .requestMatchers("/api/v1/admin/**")
                                        .hasRole("ADMIN")
                                        .requestMatchers("/api/v1/organizer/**")
                                        .hasRole("ORGANIZER")
                                        .anyRequest()
                                        .authenticated())
                .oauth2ResourceServer(
                        oauth ->
                                oauth.authenticationEntryPoint((request, response, exception) ->
                                        SecurityErrorResponse.write(objectMapper, request, response,
                                                HttpStatus.UNAUTHORIZED, "AUTHENTICATION_REQUIRED", "Authentication required"))
                                .jwt(
                                        jwt ->
                                                jwt.jwtAuthenticationConverter(
                                                        jwtAuthenticationConverter)))
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((request, response, exception) ->
                                SecurityErrorResponse.write(objectMapper, request, response,
                                        HttpStatus.UNAUTHORIZED, "AUTHENTICATION_REQUIRED", "Authentication required"))
                        .accessDeniedHandler((request, response, exception) ->
                                SecurityErrorResponse.write(objectMapper, request, response,
                                        HttpStatus.FORBIDDEN, "EVENT_ACCESS_DENIED", "Access denied")))
                .build();
    }
}
