package com.prestigeplanner.event.unit;

import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.prestigeplanner.event.config.SecurityConfig;
import com.prestigeplanner.event.controller.PublicEventController;
import com.prestigeplanner.event.service.EventQueryService;
import com.prestigeplanner.event.controller.OrganizerEventController;
import com.prestigeplanner.event.service.EventManagementService;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(controllers = {OrganizerEventController.class, PublicEventController.class})
@Import(SecurityConfig.class)
class EventTokenTypeTest {
    private static final String ISSUER = "https://issuer.example";
    private static final UUID USER = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final RSAKey KEY;
    private static final HttpServer JWK_SERVER;
    static {
        try {
            KEY = new RSAKeyGenerator(2048).keyID("test-key").generate();
            JWK_SERVER = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            JWK_SERVER.createContext("/jwks", exchange -> {
                byte[] body = ("{\"keys\":[" + KEY.toPublicJWK().toJSONString() + "]}").getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                try (var output = exchange.getResponseBody()) { output.write(body); }
            });
            JWK_SERVER.start();
        } catch (Exception e) { throw new ExceptionInInitializerError(e); }
    }
    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.security.oauth2.resourceserver.jwt.jwk-set-uri", () -> "http://127.0.0.1:" + JWK_SERVER.getAddress().getPort() + "/jwks");
        registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", () -> ISSUER);
    }
    @AfterAll static void stopServer() { JWK_SERVER.stop(0); }
    @Autowired MockMvc mvc;
    @MockBean EventManagementService service;
    @MockBean EventQueryService queries;

    @Test
    void onlyAccessTokensReachController() throws Exception {
        mvc.perform(get("/api/v1/organizer/events").header("Authorization", "Bearer " + token("access")))
                .andExpect(status().isOk());
        verify(service).findByOwner(USER);
        mvc.perform(get("/api/v1/events")).andExpect(status().isOk());
        for (String type : new String[] {"service", "delegated_access", "missing"}) {
            mvc.perform(get("/api/v1/organizer/events").header("Authorization", "Bearer " + token(type)))
                    .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("AUTHENTICATION_REQUIRED"))
                    .andExpect(jsonPath("$.correlationId").isNotEmpty()).andExpect(jsonPath("$.details").isArray());
            mvc.perform(get("/api/v1/events").header("Authorization", "Bearer " + token(type)))
                    .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("AUTHENTICATION_REQUIRED"));
        }
    }
    private static String token(String type) throws Exception {
        JWTClaimsSet.Builder claims = new JWTClaimsSet.Builder().issuer(ISSUER).subject(USER.toString())
                .issueTime(new Date()).expirationTime(new Date(System.currentTimeMillis() + 60000)).claim("role", "ORGANIZER");
        if (!"missing".equals(type)) claims.claim("typ", type);
        SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(KEY.getKeyID()).build(), claims.build());
        jwt.sign(new RSASSASigner(KEY));
        return jwt.serialize();
    }
}
