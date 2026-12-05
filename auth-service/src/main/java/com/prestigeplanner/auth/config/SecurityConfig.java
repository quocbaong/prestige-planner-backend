package com.prestigeplanner.auth.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.web.SecurityFilterChain;

import java.util.List;
import java.util.Locale;

@Configuration
public class SecurityConfig {
    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    SecurityFilterChain authSecurity(HttpSecurity http, ObjectMapper objectMapper) throws Exception {
        return http.csrf(c -> c.disable())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(
                        a -> a.requestMatchers(
                                                "/actuator/health/**",
                                                "/actuator/prometheus",
                                                "/.well-known/jwks.json",
                                                "/api/v1/internal/service-tokens",
                                                "/api/v1/auth/login",
                                                "/api/v1/auth/google",
                                                "/api/v1/auth/register",
                                                "/api/v1/auth/verify-otp",
                                                "/api/v1/auth/resend-otp",
                                                "/api/v1/auth/forgot-password",
                                                "/api/v1/auth/verify-reset-otp",
                                                "/api/v1/auth/reset-password",
                                                "/api/v1/auth/refresh",
                                                // Logout is deliberately public. The refresh cookie
                                                // names the session on its own, so a user whose access
                                                // token has already expired can still end it -- and with
                                                // no credentials at all the call is a no-op. CSRF cannot
                                                // weaponise it: SameSite=Strict keeps the cookie off a
                                                // cross-site request, and the access token lives in JS
                                                // memory, which no other site can read or set.
                                                "/api/v1/auth/logout")
                                        .permitAll()
                                .requestMatchers("/api/v1/internal/account-access-checks", "/api/v1/internal/ai-authorizations", "/api/v1/internal/ai-authorizations/**")
                                        .authenticated()
                                .requestMatchers("/api/v1/auth/change-password")
                                        .authenticated()
                                .requestMatchers("/api/v1/admin/settings/security", "/api/v1/admin/users/**")
                                        .hasRole("ADMIN")
                                .anyRequest()
                                        .denyAll())
                .oauth2ResourceServer(
                        oauth -> oauth.jwt(
                                jwt -> jwt.jwtAuthenticationConverter(
                                        token -> {
                                            String role = token.getClaimAsString("role");
                                            var authorities = role == null || role.isBlank()
                                                    ? List.<SimpleGrantedAuthority>of()
                                                    : List.of(new SimpleGrantedAuthority(
                                                            "ROLE_" + role.toUpperCase(Locale.ROOT)));
                                            return new JwtAuthenticationToken(token, authorities);
                                        })))
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((request, response, exception) ->
                                SecurityErrorResponse.write(objectMapper, request, response,
                                        HttpStatus.UNAUTHORIZED, "AUTHENTICATION_REQUIRED", "Authentication required"))
                        .accessDeniedHandler((request, response, exception) ->
                                SecurityErrorResponse.write(objectMapper, request, response,
                                        HttpStatus.FORBIDDEN, "AUTH_ACCESS_DENIED", "Access denied")))
                .build();
    }
}
