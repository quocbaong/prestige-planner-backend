package com.prestigeplanner.user.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.http.HttpStatus;

import java.util.List;

@Configuration
public class SecurityConfig {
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
                                                "/api/v1/admin/settings/branding")
                                        .hasRole("ADMIN")
                                        .requestMatchers("/api/v1/users/me/bank-account").hasRole("ORGANIZER")
                                        .requestMatchers("/api/v1/users", "/api/v1/users/**")
                                        .authenticated()
                                        .anyRequest()
                                        .denyAll())
                .oauth2ResourceServer(o -> o.jwt(j -> j.jwtAuthenticationConverter(converter)))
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
