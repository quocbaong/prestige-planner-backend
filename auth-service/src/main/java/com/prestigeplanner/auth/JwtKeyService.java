package com.prestigeplanner.auth;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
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
class JwtKeyService {
    private final JdbcTemplate jdbc;
    private final String issuer;
    private final long accessSeconds;
    private volatile RSAKey activeKey;

    JwtKeyService(JdbcTemplate jdbc, @Value("${prestigeplanner.auth.issuer}") String issuer,
                  @Value("${prestigeplanner.auth.access-token-seconds}") long accessSeconds) {
        this.jdbc = jdbc; this.issuer = issuer; this.accessSeconds = accessSeconds;
    }

    @PostConstruct void loadOrCreate() throws Exception {
        var rows = jdbc.query("select key_id, private_key_pkcs8, public_key_x509 from auth_signing_keys where active=true",
                (rs, n) -> new String[]{rs.getString(1), rs.getString(2), rs.getString(3)});
        if (rows.isEmpty()) {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA"); generator.initialize(2048);
            KeyPair pair = generator.generateKeyPair(); String kid = UUID.randomUUID().toString();
            try {
                jdbc.update("insert into auth_signing_keys(key_id,algorithm,private_key_pkcs8,public_key_x509) values (?,?,?,?)",
                        kid, "RS256", Base64.getEncoder().encodeToString(pair.getPrivate().getEncoded()),
                        Base64.getEncoder().encodeToString(pair.getPublic().getEncoded()));
            } catch (DuplicateKeyException ignored) { /* another Auth instance won */ }
            rows = jdbc.query("select key_id, private_key_pkcs8, public_key_x509 from auth_signing_keys where active=true",
                    (rs, n) -> new String[]{rs.getString(1), rs.getString(2), rs.getString(3)});
        }
        String[] row = rows.getFirst(); KeyFactory factory = KeyFactory.getInstance("RSA");
        var privateKey = (RSAPrivateKey) factory.generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(row[1])));
        var publicKey = (RSAPublicKey) factory.generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(row[2])));
        activeKey = new RSAKey.Builder(publicKey).privateKey(privateKey).keyID(row[0]).algorithm(JWSAlgorithm.RS256).build();
    }

    String accessToken(Credential c) {
        return accessToken(c, null);
    }

    String accessToken(Credential c, String fullName) {
        try {
            Instant now = Instant.now();
            JWTClaimsSet.Builder builder = new JWTClaimsSet.Builder().issuer(issuer).subject(c.email())
                    .claim("userId", c.userId().toString()).claim("role", c.role()).claim("typ", "access");
            if (fullName != null && !fullName.isBlank()) builder.claim("fullName", fullName);
            JWTClaimsSet claims = builder.issueTime(Date.from(now))
                    .expirationTime(Date.from(now.plusSeconds(accessSeconds))).build();
            SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(activeKey.getKeyID()).build(), claims);
            jwt.sign(new RSASSASigner(activeKey)); return jwt.serialize();
        } catch (JOSEException e) { throw new IllegalStateException("Cannot sign token", e); }
    }

    UUID verifiedUserId(String token) {
        try {
            SignedJWT jwt = SignedJWT.parse(token);
            if (!jwt.verify(new RSASSAVerifier(activeKey.toRSAPublicKey()))
                    || jwt.getJWTClaimsSet().getExpirationTime().before(new Date())
                    || !issuer.equals(jwt.getJWTClaimsSet().getIssuer())
                    || !"access".equals(jwt.getJWTClaimsSet().getStringClaim("typ"))) return null;
            return UUID.fromString(jwt.getJWTClaimsSet().getStringClaim("userId"));
        } catch (Exception ignored) { return null; }
    }

    Map<String,Object> jwks() { return Map.of("keys", java.util.List.of(activeKey.toPublicJWK().toJSONObject())); }
}
