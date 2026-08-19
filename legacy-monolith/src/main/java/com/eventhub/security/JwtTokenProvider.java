package com.eventhub.security;

import com.eventhub.config.JwtConfig;
import com.eventhub.domain.entity.User;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;
import com.nimbusds.jose.jwk.JWKSelector;
import com.nimbusds.jose.jwk.JWKMatcher;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.RemoteJWKSet;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jwt.SignedJWT;
import java.net.URL;

@Component
@RequiredArgsConstructor
public class JwtTokenProvider {

    private final JwtConfig jwtProperties;
    private volatile RemoteJWKSet<SecurityContext> jwkSource;

    public String generateAccessToken(User user) {
        Map<String, Object> claims = new HashMap<>();
        claims.put("role", user.getRole().name());
        return createToken(claims, user.getEmail(), jwtProperties.getAccessTokenExpiry() * 1000);
    }

    public String generateRefreshToken(User user) {
        return createToken(new HashMap<>(), user.getEmail(), jwtProperties.getRefreshTokenExpiry() * 1000);
    }

    private String createToken(Map<String, Object> claims, String subject, long expiration) {
        return Jwts.builder()
                .claims(claims)
                .subject(subject)
                .issuedAt(new Date(System.currentTimeMillis()))
                .expiration(new Date(System.currentTimeMillis() + expiration))
                .signWith(getSigningKey())
                .compact();
    }

    public boolean validateToken(String token) {
        try {
            Jwts.parser()
                    .verifyWith(getSigningKey())
                    .build()
                    .parseSignedClaims(token);
            return true;
        } catch (Exception e) {
            return validateAsymmetric(token);
        }
    }

    private boolean validateAsymmetric(String token) {
        try {
            SignedJWT jwt = SignedJWT.parse(token);
            var matcher = new JWKMatcher.Builder().keyID(jwt.getHeader().getKeyID()).build();
            return jwkSource().get(new JWKSelector(matcher), null).stream().filter(RSAKey.class::isInstance)
                    .map(RSAKey.class::cast).anyMatch(key -> {
                        try { return jwt.verify(new RSASSAVerifier(key.toRSAPublicKey()))
&& jwt.getJWTClaimsSet().getExpirationTime().after(new Date())
                                && jwtProperties.getIssuer().equals(jwt.getJWTClaimsSet().getIssuer())
                                && "access".equals(jwt.getJWTClaimsSet().getStringClaim("typ")); }
                        catch (Exception ignored) { return false; }
                    });
        } catch (Exception ignored) { return false; }
    }

    private RemoteJWKSet<SecurityContext> jwkSource() throws Exception {
        RemoteJWKSet<SecurityContext> result = jwkSource;
        if (result == null) {
            synchronized (this) {
                result = jwkSource;
                if (result == null) jwkSource = result = new RemoteJWKSet<>(new URL(jwtProperties.getJwksUri()));
            }
        }
        return result;
    }

    public String getEmailFromToken(String token) {
        try { return extractClaim(token, Claims::getSubject); }
        catch (Exception ignored) {
            try { return SignedJWT.parse(token).getJWTClaimsSet().getSubject(); }
            catch (Exception invalid) { throw new IllegalArgumentException("Invalid JWT", invalid); }
        }
    }

    private <T> T extractClaim(String token, Function<Claims, T> claimsResolver) {
        final Claims claims = extractAllClaims(token);
        return claimsResolver.apply(claims);
    }

    private Claims extractAllClaims(String token) {
        return Jwts.parser()
                .verifyWith(getSigningKey())
                .build()
                .parseSignedClaims(token)
                .getPayload();
    }

    private SecretKey getSigningKey() {
        byte[] keyBytes = jwtProperties.getSecret().getBytes(StandardCharsets.UTF_8);
        return Keys.hmacShaKeyFor(keyBytes);
    }
}
