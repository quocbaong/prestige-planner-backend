package com.prestigeplanner.auth.unit;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.SignedJWT;
import com.prestigeplanner.auth.repository.*;
import com.prestigeplanner.auth.service.*;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;
import java.security.KeyPairGenerator;
import java.security.interfaces.*;
import java.time.Instant;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DelegatedGrantIssuerTest {
    @Test void signedGrantAndDenials() throws Exception {
        var repo=mock(AiAuthorizationIntentRepository.class);
        var access=mock(AccountAccessCheckService.class);
        var service=new AiAuthorizationIntentService(repo,access,new ObjectMapper());
        var generator=KeyPairGenerator.getInstance("RSA"); generator.initialize(2048); var pair=generator.generateKeyPair();
        var key=new RSAKey.Builder((RSAPublicKey)pair.getPublic()).privateKey((RSAPrivateKey)pair.getPrivate()).keyID("test").build();
        var keys=new JwtKeyService(mock(SigningKeyRepository.class),"issuer",900); ReflectionTestUtils.setField(keys,"activeKey",key);
        UUID id=UUID.randomUUID(), user=UUID.randomUUID(); Instant expiry=Instant.now().plusSeconds(30);
        when(access.check(user)).thenReturn(new AccountAccessCheckService.Result(true,null,Instant.now()));
        var intent=new AiAuthorizationIntentRepository.Intent(id,user,"chat-service","hash",expiry,null,1,"run",List.of("order:read"));
        when(repo.byId(id)).thenReturn(Optional.of(intent));
        var grant=service.grant(id,"run","order-service",List.of("order:read"),keys);
        var jwt=SignedJWT.parse(grant.grantToken()); var c=jwt.getJWTClaimsSet();
        assertTrue(jwt.verify(new RSASSAVerifier(key.toRSAPublicKey())));
        assertEquals(Set.of("iss","sub","aud","typ","act","run_id","authorization_ref","scopes","jti","iat","exp"),c.getClaims().keySet());
        assertEquals("issuer",c.getIssuer()); assertEquals(user.toString(),c.getSubject()); assertEquals(List.of("order-service"),c.getAudience());
        assertEquals("delegated_access",c.getStringClaim("typ")); assertEquals("ai-service",c.getStringClaim("act"));
        assertEquals("run",c.getStringClaim("run_id")); assertEquals(id.toString(),c.getStringClaim("authorization_ref"));
        assertEquals(List.of("order:read"),c.getStringListClaim("scopes")); UUID.fromString(c.getJWTID());
        assertTrue(c.getExpirationTime().getTime()-c.getIssueTime().getTime()<=60000); assertFalse(grant.expiresAt().isAfter(expiry));
        assertEquals(grant.expiresAt(),c.getExpirationTime().toInstant());
        assertForbidden(() -> service.grant(id,"other","order-service",List.of("order:read"),keys));
        assertForbidden(() -> service.grant(id,"run","ticket-service",List.of("order:read"),keys));
        assertForbidden(() -> service.grant(id,"run","ticket-service",List.of("ticket:read"),keys));
        when(repo.byId(id)).thenReturn(Optional.of(new AiAuthorizationIntentRepository.Intent(id,user,"chat-service","hash",expiry,Instant.now(),1,"run",List.of("order:read"))));
        assertForbidden(() -> service.grant(id,"run","order-service",List.of("order:read"),keys));
        when(repo.byId(id)).thenReturn(Optional.of(new AiAuthorizationIntentRepository.Intent(id,user,"chat-service","hash",Instant.now().minusSeconds(1),null,1,"run",List.of("order:read"))));
        assertForbidden(() -> service.grant(id,"run","order-service",List.of("order:read"),keys));
    }
    void assertForbidden(org.junit.jupiter.api.function.Executable call) { assertEquals(403,assertThrows(ResponseStatusException.class,call).getStatusCode().value()); }
}
