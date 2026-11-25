package com.prestigeplanner.auth.service;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.prestigeplanner.auth.entity.Credential;
import com.prestigeplanner.auth.repository.SigningKeyRepository;

import jakarta.annotation.PostConstruct;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.Map;
import java.util.UUID;

@Service
public class JwtKeyService {
    private final SigningKeyRepository keys;
    private final String issuer;
    private final long accessSeconds;
    private volatile RSAKey activeKey;

    public JwtKeyService(
            SigningKeyRepository keys,
            @Value("${prestigeplanner.auth.issuer}") String issuer,
            @Value("${prestigeplanner.auth.access-token-seconds}") long accessSeconds) {
        this.keys = keys;
        this.issuer = issuer;
        this.accessSeconds = accessSeconds;
    }

    @PostConstruct
    void loadOrCreate() throws Exception {
        var rows = keys.active();
        if (rows.isEmpty()) {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            KeyPair pair = generator.generateKeyPair();
            String kid = UUID.randomUUID().toString();
            keys.insert(
                    kid,
                    Base64.getEncoder().encodeToString(pair.getPrivate().getEncoded()),
                    Base64.getEncoder().encodeToString(pair.getPublic().getEncoded()));
            rows = keys.active();
        }
        String[] row = rows.getFirst();
        KeyFactory factory = KeyFactory.getInstance("RSA");
        var privateKey =
                (RSAPrivateKey)
                        factory.generatePrivate(
                                new PKCS8EncodedKeySpec(Base64.getDecoder().decode(row[1])));
        var publicKey =
                (RSAPublicKey)
                        factory.generatePublic(
                                new X509EncodedKeySpec(Base64.getDecoder().decode(row[2])));
        activeKey =
                new RSAKey.Builder(publicKey)
                        .privateKey(privateKey)
                        .keyID(row[0])
                        .algorithm(JWSAlgorithm.RS256)
                        .build();
    }

    public String accessToken(Credential c) {
        return accessToken(c, null);
    }

    public String accessToken(Credential c, String fullName) {
        try {
            Instant now = Instant.now();
            JWTClaimsSet.Builder builder =
                    new JWTClaimsSet.Builder()
                            .issuer(issuer)
                            .subject(c.getEmail())
                            .claim("userId", c.getUserId().toString())
                            .claim("role", c.getRole())
                            .claim("typ", "access");
            if (fullName != null && !fullName.isBlank()) builder.claim("fullName", fullName);
            JWTClaimsSet claims =
                    builder.issueTime(Date.from(now))
                            .expirationTime(Date.from(now.plusSeconds(accessSeconds)))
                            .build();
            SignedJWT jwt =
                    new SignedJWT(
                            new JWSHeader.Builder(JWSAlgorithm.RS256)
                                    .keyID(activeKey.getKeyID())
                                    .build(),
                            claims);
            jwt.sign(new RSASSASigner(activeKey));
            return jwt.serialize();
        } catch (JOSEException e) {
            throw new IllegalStateException("Cannot sign token", e);
        }
    }

    public String serviceToken(String clientId, String audience, String scope, long ttl) {
        try {
            Instant now = Instant.now();
            var builder = new JWTClaimsSet.Builder().issuer(issuer).subject(clientId)
                    .audience(audience).claim("typ", "service")
                    .issueTime(Date.from(now)).expirationTime(Date.from(now.plusSeconds(ttl)))
                    .jwtID(UUID.randomUUID().toString());
            if (scope != null) builder.claim("scope", scope);
            SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256)
                    .keyID(activeKey.getKeyID()).build(), builder.build());
            jwt.sign(new RSASSASigner(activeKey));
            return jwt.serialize();
        } catch (JOSEException e) {
            throw new IllegalStateException("Cannot sign token", e);
        }
    }

    public String delegatedGrant(UUID userId, String audience, java.util.List<String> scopes, String runId, UUID authorizationRef, long ttl, Instant deadline) {
        try {
            Instant now = Instant.now();
            var claims = new JWTClaimsSet.Builder().issuer(issuer).subject(userId.toString())
                    .audience(audience).claim("typ", "delegated_access").claim("act", "ai-service")
                    .claim("run_id", runId).claim("authorization_ref", authorizationRef.toString())
                    .claim("scopes", scopes).jwtID(UUID.randomUUID().toString())
                    .issueTime(Date.from(now)).expirationTime(Date.from(now.plusSeconds(ttl).isBefore(deadline) ? now.plusSeconds(ttl) : deadline)).build();
            var jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(activeKey.getKeyID()).build(), claims);
            jwt.sign(new RSASSASigner(activeKey));
            return jwt.serialize();
        } catch (JOSEException e) {
            throw new IllegalStateException("Cannot sign token", e);
        }
    }

    public UUID verifiedUserId(String token) {
        try {
            SignedJWT jwt = SignedJWT.parse(token);
            if (!jwt.verify(new RSASSAVerifier(activeKey.toRSAPublicKey()))
                    || jwt.getJWTClaimsSet().getExpirationTime().before(new Date())
                    || !issuer.equals(jwt.getJWTClaimsSet().getIssuer())
                    || !"access".equals(jwt.getJWTClaimsSet().getStringClaim("typ"))) return null;
            return UUID.fromString(jwt.getJWTClaimsSet().getStringClaim("userId"));
        } catch (Exception ignored) {
            return null;
        }
    }

    public Map<String, Object> jwks() {
        return Map.of("keys", java.util.List.of(activeKey.toPublicJWK().toJSONObject()));
    }
}
