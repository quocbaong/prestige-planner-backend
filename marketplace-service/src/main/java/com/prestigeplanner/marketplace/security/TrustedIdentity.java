package com.prestigeplanner.marketplace.security;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
public class TrustedIdentity {
    private final JwtDecoder decoder;

    public TrustedIdentity(@Value("${AUTH_JWKS_URI:http://localhost:8081/.well-known/jwks.json}") String jwksUri,
                           @Value("${AUTH_ISSUER:http://localhost:8081}") String issuer) {
        NimbusJwtDecoder jwtDecoder = NimbusJwtDecoder.withJwkSetUri(jwksUri).build();
        jwtDecoder.setJwtValidator(JwtValidators.createDefaultWithIssuer(issuer));
        this.decoder = jwtDecoder;
    }

    public Jwt require(HttpServletRequest request) {
        String header = request.getHeader("Authorization");
        if (header == null || !header.startsWith("Bearer ")) throw unauthorized();
        try {
            Jwt jwt = decoder.decode(header.substring(7));
            if (!"access".equals(jwt.getClaimAsString("typ")) || jwt.getClaimAsString("userId") == null) throw unauthorized();
            return jwt;
        } catch (JwtException ex) {
            throw unauthorized();
        }
    }

    private ResponseStatusException unauthorized() {
        return new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication required");
    }
}
