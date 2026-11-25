package com.prestigeplanner.auth.unit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.SignedJWT;
import com.prestigeplanner.auth.config.ServiceClientProperties;
import com.prestigeplanner.auth.controller.ServiceTokenController;
import com.prestigeplanner.auth.entity.Credential;
import com.prestigeplanner.auth.exception.AuthExceptionHandler;
import com.prestigeplanner.auth.repository.SigningKeyRepository;
import com.prestigeplanner.auth.service.JwtKeyService;
import com.prestigeplanner.auth.service.ServiceTokenService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.util.UUID;

@ExtendWith(OutputCaptureExtension.class)
class ServiceTokenIssuerTest {
    private static final String SECRET = "test-secret-do-not-log";
    private final ObjectMapper mapper = new ObjectMapper();
    private JwtKeyService keys;
    private MockMvc mvc;

    @BeforeEach
    void setup() throws Exception {
        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        var pair = generator.generateKeyPair();
        var key = new RSAKey.Builder((RSAPublicKey) pair.getPublic())
                .privateKey((RSAPrivateKey) pair.getPrivate()).keyID("test-key").build();
        keys = new JwtKeyService(mock(SigningKeyRepository.class), "test-issuer", 900);
        ReflectionTestUtils.setField(keys, "activeKey", key);
        var config = new ServiceClientProperties(123, SECRET, "", "chat-service", "ai-service", "ai:context:read", "", SECRET, "chat-service", "chat:realtime:publish");
        mvc = MockMvcBuilders.standaloneSetup(new ServiceTokenController(new ServiceTokenService(config, keys), mapper))
                .setControllerAdvice(new AuthExceptionHandler()).build();
    }

    private String body(String client, String secret, String audience, String extra) {
        return "{\"grant_type\":\"client_credentials\",\"client_id\":\"" + client
                + "\",\"client_secret\":\"" + secret + "\",\"audience\":\"" + audience + "\"" + extra + "}";
    }

    private org.springframework.test.web.servlet.ResultActions request(String body) throws Exception {
        return mvc.perform(post("/api/v1/internal/service-tokens").contentType("application/json").content(body));
    }

    @Test
    void issuesSignedSingleAudienceTokensWithoutLoggingSecrets(CapturedOutput logs) throws Exception {
        String request = body("ai-service", SECRET, "chat-service", "");
        String response = request(request).andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.token_type").value("Bearer")).andExpect(jsonPath("$.expires_in").value(123))
                .andReturn().getResponse().getContentAsString();
        String token = mapper.readTree(response).get("access_token").asText();
        SignedJWT jwt = SignedJWT.parse(token);
        var claims = jwt.getJWTClaimsSet();
        var jwk = RSAKey.parse(mapper.writeValueAsString(((java.util.List<?>) keys.jwks().get("keys")).getFirst()));
        assertTrue(jwt.verify(new RSASSAVerifier(jwk)));
        assertEquals("service", claims.getStringClaim("typ"));
        assertEquals("test-issuer", claims.getIssuer());
        assertEquals(java.util.List.of("chat-service"), claims.getAudience());
        assertEquals("ai-service", claims.getSubject());
        assertEquals(123, (claims.getExpirationTime().getTime() - claims.getIssueTime().getTime()) / 1000);
        UUID.fromString(claims.getJWTID());
        assertNull(claims.getClaim("scope"));
        assertNull(keys.verifiedUserId(token));
        String second = mapper.readTree(request(request).andReturn().getResponse().getContentAsString()).get("access_token").asText();
        assertNotEquals(claims.getJWTID(), SignedJWT.parse(second).getJWTClaimsSet().getJWTID());
        String scoped = mapper.readTree(request(body("ai-service", SECRET, "chat-service", ",\"scope\":\"ai:context:read\""))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).get("access_token").asText();
        assertEquals("ai:context:read", SignedJWT.parse(scoped).getJWTClaimsSet().getStringClaim("scope"));
        assertFalse(logs.getOut().contains(SECRET));
        assertFalse(logs.getOut().contains(token));
        assertFalse(logs.getOut().contains(scoped));
        var credential = mock(Credential.class);
        when(credential.getEmail()).thenReturn("test@example.test");
        when(credential.getUserId()).thenReturn(UUID.randomUUID());
        assertEquals("access", SignedJWT.parse(keys.accessToken(credential)).getJWTClaimsSet().getStringClaim("typ"));
    }

    @Test
    void rejectsInvalidCredentialsAudienceScopeAndUnknownFields(CapturedOutput logs) throws Exception {
        request(body("ai-service", "wrong", "chat-service", "")).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").exists()).andExpect(jsonPath("$.message").exists())
                .andExpect(jsonPath("$.correlationId").exists()).andExpect(jsonPath("$.details").isArray());
        request(body("unknown", SECRET, "chat-service", "")).andExpect(status().isUnauthorized());
        request(body("chat-service", "anything", "ai-service", "")).andExpect(status().isUnauthorized());
        request(body("ai-service", SECRET, "other", "")).andExpect(status().isForbidden());
        request(body("ai-service", SECRET, "chat-service", ",\"scope\":\"unknown\"" )).andExpect(status().isForbidden());
        request(body("ai-service", SECRET, "chat-service", ",\"extra\":true")).andExpect(status().isBadRequest());
        assertFalse(logs.getAll().contains(SECRET));
    }

    @Test
    void applicationDefaultsAllowAiContextScopeOnly() throws Exception {
        var environment = new MockEnvironment();
        new YamlPropertySourceLoader().load("application", new ClassPathResource("application.yml"))
                .forEach(environment.getPropertySources()::addLast);
        String aiScopes = environment.getProperty("prestigeplanner.auth.service-clients.ai-scopes");
        String chatScopes = environment.getProperty("prestigeplanner.auth.service-clients.chat-scopes");
        String ticketAudiences = environment.getProperty("prestigeplanner.auth.service-clients.ticket-audiences");
        String ticketScopes = environment.getProperty("prestigeplanner.auth.service-clients.ticket-scopes");
        assertEquals("chat-service,auth-service", ticketAudiences);
        assertEquals("chat:realtime:publish,auth:ai-authorization:introspect", ticketScopes);
        var config = new ServiceClientProperties(300, SECRET, SECRET, "chat-service", "ai-service", aiScopes, chatScopes, SECRET, ticketAudiences, ticketScopes);
        mvc = MockMvcBuilders.standaloneSetup(new ServiceTokenController(new ServiceTokenService(config, keys), mapper))
                .setControllerAdvice(new AuthExceptionHandler()).build();

        String response = request(body("ai-service", SECRET, "chat-service", ",\"scope\":\"ai:context:read\""))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        var claims = SignedJWT.parse(mapper.readTree(response).get("access_token").asText()).getJWTClaimsSet();
        assertEquals("ai:context:read", claims.getStringClaim("scope"));
        assertEquals(java.util.List.of("chat-service"), claims.getAudience());
        assertEquals("ai-service", claims.getSubject());
        request(body("ai-service", SECRET, "chat-service", ",\"scope\":\"unknown\""))
                .andExpect(status().isForbidden());
        request(body("chat-service", SECRET, "ai-service", ",\"scope\":\"ai:context:read\""))
                .andExpect(status().isForbidden());
    }

    @Test
    void ticketClientIssuesScopedTokenAndRejectsUnauthorizedRequests() throws Exception {
        String scope = ",\"scope\":\"chat:realtime:publish\"";
        String response = request(body("ticket-service", SECRET, "chat-service", scope))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        SignedJWT jwt = SignedJWT.parse(mapper.readTree(response).get("access_token").asText());
        var jwk = RSAKey.parse(mapper.writeValueAsString(((java.util.List<?>) keys.jwks().get("keys")).getFirst()));
        assertTrue(jwt.verify(new RSASSAVerifier(jwk)));
        var claims = jwt.getJWTClaimsSet();
        assertEquals("ticket-service", claims.getSubject());
        assertEquals(java.util.List.of("chat-service"), claims.getAudience());
        assertEquals("chat:realtime:publish", claims.getStringClaim("scope"));
        request(body("ticket-service", "wrong", "chat-service", scope)).andExpect(status().isUnauthorized());
        request(body("ticket-service", SECRET, "ai-service", scope)).andExpect(status().isForbidden());
        request(body("ticket-service", SECRET, "chat-service", ",\"scope\":\"other\""))
                .andExpect(status().isForbidden());

        var blankConfig = new ServiceClientProperties(300, SECRET, SECRET, "chat-service", "ai-service",
                "", "", " ", "chat-service", "chat:realtime:publish");
        mvc = MockMvcBuilders.standaloneSetup(new ServiceTokenController(new ServiceTokenService(blankConfig, keys), mapper))
                .setControllerAdvice(new AuthExceptionHandler()).build();
        request(body("ticket-service", " ", "chat-service", scope)).andExpect(status().isUnauthorized());
    }

    @Test
    void initialScopeListsDenyRequestedScopesForBothClients() {
        var config = new ServiceClientProperties(300, SECRET, SECRET, "chat-service", "ai-service", "", "", "", "chat-service", "chat:realtime:publish");
        var service = new ServiceTokenService(config, keys);
        var ai = assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> service.issue("ai-service", SECRET, "chat-service", "ai:context:read"));
        var chat = assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> service.issue("chat-service", SECRET, "ai-service", "ai:context:read"));
        assertEquals(403, ai.getStatusCode().value());
        assertEquals(403, chat.getStatusCode().value());
        assertDoesNotThrow(() -> service.issue("chat-service", SECRET, "ai-service", null));
    }
    @Test
    void ownerClientsCanObtainIntrospectionTokens() throws Exception {
        var config = new ServiceClientProperties(300, SECRET, SECRET, "auth-service", "auth-service",
                "auth:ai-grant:issue,order:ai-ownership,ticket:ai-ownership", "auth:ai-authorization:introspect",
                SECRET, "auth-service", "auth:ai-authorization:introspect",
                SECRET, "auth-service", "auth:ai-authorization:introspect",
                SECRET, "auth-service", "auth:ai-authorization:introspect");
        var service = new ServiceTokenService(config, keys);
        for (String client : java.util.List.of("order-service", "event-service", "ticket-service")) {
            var claims = SignedJWT.parse(service.issue(client, SECRET, "auth-service", "auth:ai-authorization:introspect")).getJWTClaimsSet();
            assertEquals(client, claims.getSubject());
            assertEquals(java.util.List.of("auth-service"), claims.getAudience());
            assertEquals("auth:ai-authorization:introspect", claims.getStringClaim("scope"));
            assertThrows(org.springframework.web.server.ResponseStatusException.class,
                    () -> service.issue(client, SECRET, "auth-service", "auth:ai-grant:issue"));
        }
    }

}
