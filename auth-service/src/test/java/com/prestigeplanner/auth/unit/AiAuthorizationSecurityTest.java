package com.prestigeplanner.auth.unit;
import com.prestigeplanner.auth.config.SecurityConfig;
import com.prestigeplanner.auth.controller.AiAuthorizationIntentController;
import com.prestigeplanner.auth.service.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.test.web.servlet.MockMvc;
import java.time.Instant;
import java.util.List;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
@WebMvcTest(AiAuthorizationIntentController.class)
@Import(SecurityConfig.class)
class AiAuthorizationSecurityTest {
    @Autowired MockMvc mvc; @MockBean JwtDecoder decoder; @MockBean JwtKeyService keys; @MockBean AiAuthorizationIntentService service;
    Jwt token(String typ,String aud,String sub,String scope) { return Jwt.withTokenValue("test").header("alg","RS256").subject(sub).audience(List.of(aud)).claim("typ",typ).claim("scope",scope).issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(300)).build(); }
    void expect(String typ,String aud,String sub,String scope,int expected) throws Exception {
        when(decoder.decode("test")).thenReturn(token(typ,aud,sub,scope));
        mvc.perform(post("/api/v1/internal/ai-authorizations/introspect").header("Authorization","Bearer test").contentType("application/json").content("{\"authorizationRef\":\"00000000-0000-0000-0000-000000000001\"}")).andExpect(status().is(expected));
    }
    @Test void enforcesIdentity() throws Exception {
        when(service.introspect(any())).thenReturn(new AiAuthorizationIntentService.Decision(false,null,null,null)); String s="auth:ai-authorization:introspect";
        for (String client:List.of("chat-service","ticket-service","event-service","order-service")) expect("service","auth-service",client,s,200);
        expect("access","auth-service","chat-service",s,401); expect("delegated_access","auth-service","chat-service",s,401);
        expect("service","other","chat-service",s,401); expect("service","auth-service","ai-service",s,403); expect("service","auth-service","chat-service","wrong",403);
    }
    @Test void rejectsInvalidUserToken() throws Exception {
        when(decoder.decode("test")).thenReturn(token("service","auth-service","chat-service","auth:ai-authorization:register"));
        var generator=java.security.KeyPairGenerator.getInstance("RSA"); generator.initialize(2048);
        var pair=generator.generateKeyPair();
        var key=new com.nimbusds.jose.jwk.RSAKey.Builder((java.security.interfaces.RSAPublicKey)pair.getPublic())
                .privateKey((java.security.interfaces.RSAPrivateKey)pair.getPrivate()).keyID("test").build();
        var real=new JwtKeyService(mock(com.prestigeplanner.auth.repository.SigningKeyRepository.class),"issuer",900);
        org.springframework.test.util.ReflectionTestUtils.setField(real,"activeKey",key);
        String nonAccess=real.serviceToken("chat-service","auth-service","scope",60);
        when(keys.verifiedUserId(nonAccess)).thenAnswer(i -> real.verifiedUserId(i.getArgument(0)));
        mvc.perform(post("/api/v1/internal/ai-authorizations").header("Authorization","Bearer test").header("X-User-Token",nonAccess).contentType("application/json").content("{\"runId\":\"r\",\"feature\":\"AI_CHAT\",\"resourceConstraints\":[],\"deadlineAt\":\"2030-01-01T00:00:00Z\"}")).andExpect(status().isUnauthorized());
    }
    @Test void registerAndRevokeRequireChatAndTheirOwnScopes() throws Exception {
        String registerPath="/api/v1/internal/ai-authorizations";
        String body="{\"runId\":\"r\",\"feature\":\"AI_CHAT\",\"resourceConstraints\":[],\"deadlineAt\":\"2030-01-01T00:00:00Z\"}";
        var user=java.util.UUID.randomUUID(); when(keys.verifiedUserId("access")).thenReturn(user);
        when(service.register(any(),any(),any(),any(),any(),any())).thenReturn(new AiAuthorizationIntentService.Registration(java.util.UUID.randomUUID(),Instant.now().plusSeconds(60),AiAuthorizationIntentService.SCOPES));
        when(decoder.decode("test")).thenReturn(token("service","auth-service","chat-service","auth:ai-authorization:register"));
        mvc.perform(post(registerPath).header("Authorization","Bearer test").header("X-User-Token","access").contentType("application/json").content(body)).andExpect(status().isOk());
        when(decoder.decode("test")).thenReturn(token("service","auth-service","event-service","auth:ai-authorization:register"));
        mvc.perform(post(registerPath).header("Authorization","Bearer test").header("X-User-Token","access").contentType("application/json").content(body)).andExpect(status().isForbidden());
        String path=registerPath+"/00000000-0000-0000-0000-000000000001/revoke";
        when(service.revoke(any(),any(),any(),any())).thenReturn(new AiAuthorizationIntentService.Decision(false,user,2,Instant.now()));
        when(decoder.decode("test")).thenReturn(token("service","auth-service","chat-service","auth:ai-authorization:revoke"));
        mvc.perform(post(path).header("Authorization","Bearer test").header("Idempotency-Key","key").contentType("application/json").content("{\"reason\":\"cancel\"}")).andExpect(status().isOk());
        when(decoder.decode("test")).thenReturn(token("service","auth-service","chat-service","auth:ai-authorization:register"));
        mvc.perform(post(path).header("Authorization","Bearer test").header("Idempotency-Key","key").contentType("application/json").content("{\"reason\":\"cancel\"}")).andExpect(status().isForbidden());
    }

}
