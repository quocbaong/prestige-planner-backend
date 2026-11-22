package com.prestigeplanner.user.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpMethod;

import java.util.List;

@Configuration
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
    SecurityFilterChain userSecurity(HttpSecurity http, ObjectMapper objectMapper) throws Exception {
        Converter<Jwt, AbstractAuthenticationToken> converter =
                jwt ->
                        new JwtAuthenticationToken(
                                jwt,
                                List.of(
                                        new SimpleGrantedAuthority(
                                                "ROLE_" + jwt.getClaimAsString("role"))));
        return http.csrf(c -> c.disable())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(
                        a ->
                                a.requestMatchers("/internal/**", "/actuator/**", "/v3/api-docs/**")
                                        .permitAll()
                                        .requestMatchers(
                                                "/api/v1/admin/feedback",
                                                "/api/v1/admin/feedback/**",
                                                "/api/v1/admin/upgrade-requests",
                                                "/api/v1/admin/upgrade-requests/**",
                                                "/api/v1/admin/role-revocation-requests",
                                                "/api/v1/admin/role-revocation-requests/**",
                                                "/api/v1/admin/settings/branding")
                                        .hasRole("ADMIN")
                                        .requestMatchers("/api/v1/users/me/bank-account").hasAnyRole("ORGANIZER", "VENDOR")
                                        .requestMatchers("/api/v1/users/me/**").authenticated()
                                        .requestMatchers(HttpMethod.GET, "/api/v1/users").hasRole("ADMIN")
                                        .requestMatchers(HttpMethod.PATCH, "/api/v1/users/*/verification").hasRole("ADMIN")
                                        .requestMatchers("/api/v1/users", "/api/v1/users/**")
                                        .authenticated()
                                        .anyRequest()
                                        .denyAll())
                .oauth2ResourceServer(o -> o
                        .authenticationEntryPoint((request, response, exception) ->
                                SecurityErrorResponse.write(objectMapper, request, response,
                                        HttpStatus.UNAUTHORIZED, "AUTHENTICATION_REQUIRED", "Authentication required"))
                        .jwt(j -> j.jwtAuthenticationConverter(converter)))
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((request, response, exception) ->
                                SecurityErrorResponse.write(objectMapper, request, response,
                                        HttpStatus.UNAUTHORIZED, "AUTHENTICATION_REQUIRED", "Authentication required"))
                        .accessDeniedHandler((request, response, exception) ->
                                SecurityErrorResponse.write(objectMapper, request, response,
                                        HttpStatus.FORBIDDEN, "USER_ACCESS_DENIED", "Access denied")))
                .build();
    }
}
