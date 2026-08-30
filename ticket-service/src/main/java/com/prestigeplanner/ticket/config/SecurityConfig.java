package com.prestigeplanner.ticket.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.ticket.dto.request.*;
import com.prestigeplanner.ticket.dto.response.*;

import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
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
    JwtAuthenticationConverter jwtAuthenticationConverter() {
        JwtGrantedAuthoritiesConverter scopes = new JwtGrantedAuthoritiesConverter();
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(
                jwt -> {
                    var authorities = new ArrayList<GrantedAuthority>(scopes.convert(jwt));
                    String role = jwt.getClaimAsString("role");
                    if (role != null && !role.isBlank())
                        authorities.add(
                                new SimpleGrantedAuthority(
                                        "ROLE_" + role.toUpperCase(Locale.ROOT)));
                    return authorities;
                });
        return converter;
    }

    @Bean
    SecurityFilterChain security(
            HttpSecurity http,
            JwtAuthenticationConverter converter,
            ServiceTokenFilter serviceTokenFilter,
            ObjectMapper objectMapper)
            throws Exception {
        return http.csrf(csrf -> csrf.disable())
                .sessionManagement(
                        session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(
                        auth ->
                                auth.requestMatchers("/actuator/health/**")
                                        .permitAll()
                                        .requestMatchers("/api/v1/internal/**")
                                        .permitAll()
                                        .requestMatchers("/api/v1/tickets/check-in")
                                        .hasRole("ORGANIZER")
                                        .requestMatchers("/api/v1/organizer/**")
                                        .hasRole("ORGANIZER")
                                        .requestMatchers(
                                                "/api/v1/events/{eventId}/registrations/**",
                                                "/api/v1/attendee/**")
                                        .hasRole("ATTENDEE")
                                        .anyRequest()
                                        .authenticated())
                .oauth2ResourceServer(
                        oauth -> oauth.jwt(jwt -> jwt.jwtAuthenticationConverter(converter)))
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((request, response, exception) ->
                                SecurityErrorResponse.write(objectMapper, request, response,
                                        HttpStatus.UNAUTHORIZED, "AUTHENTICATION_REQUIRED", "Authentication required"))
                        .accessDeniedHandler((request, response, exception) ->
                                SecurityErrorResponse.write(objectMapper, request, response,
                                        HttpStatus.FORBIDDEN, "TICKET_ACCESS_DENIED", "Access denied")))
                .addFilterBefore(
                        serviceTokenFilter,
                        org.springframework.security.oauth2.server.resource.web.authentication
                                .BearerTokenAuthenticationFilter.class)
                .build();
    }
}
