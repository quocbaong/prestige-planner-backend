package com.prestigeplanner.event.unit;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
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
import com.prestigeplanner.event.entity.Event;
import com.prestigeplanner.event.entity.EventStatus;
import com.prestigeplanner.event.service.EventManagementService;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(controllers = {com.prestigeplanner.event.controller.EventAiAccessController.class, PublicEventController.class})
@Import(SecurityConfig.class)
class EventAiAccessDecisionTest {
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
    @MockBean com.prestigeplanner.event.repository.EventRepository events;
    @MockBean EventQueryService queries;

    private static final String PATH = "/api/v1/internal/ai-read/event-access-decisions";
    private static final UUID EVENT = UUID.randomUUID();
    private org.springframework.test.web.servlet.ResultActions decide(String token, String action, String actor) throws Exception {
        String json = "{\"eventId\":\"" + EVENT + "\",\"action\":\"" + action + "\"" + (actor == null ? "" : ",\"actingUserRef\":\"" + actor + "\"") + "}";
        return postDecision(token, json);
    }
    private org.springframework.test.web.servlet.ResultActions postDecision(String token, String json) throws Exception {
        var req = org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(PATH).contentType("application/json").content(json);
        if (token != null) req.header("Authorization", "Bearer " + token);
        return mvc.perform(req);
    }
    @Test void decisionsAndIdentity() throws Exception {
        var event = com.prestigeplanner.event.entity.Event.builder().id(EVENT).organizerId(USER).status(com.prestigeplanner.event.entity.EventStatus.PUBLISHED).updatedAt(java.time.Instant.parse("2026-11-18T10:00:00Z")).build();
        org.mockito.Mockito.when(events.publicById(EVENT)).thenReturn(java.util.Optional.of(event));
        org.mockito.Mockito.when(events.findById(EVENT)).thenReturn(java.util.Optional.of(event));
        String valid = token("service", "event-service", "ai-service", "event:access-decision");
        decide(valid,"RAG_READ_PUBLIC",null).andExpect(status().isOk()).andExpect(jsonPath("$.allowed").value(true)).andExpect(jsonPath("$.visibility").value("PUBLIC"));
        decide(valid,"KNOWLEDGE_MANAGE",USER.toString()).andExpect(status().isOk()).andExpect(jsonPath("$.ownerRef").value(USER.toString()));
        decide(valid,"KNOWLEDGE_MANAGE",UUID.randomUUID().toString()).andExpect(status().isOk()).andExpect(jsonPath("$.reasonCode").value("NOT_OWNER")).andExpect(jsonPath("$.ownerRef").doesNotExist());
        org.mockito.Mockito.when(events.findById(EVENT)).thenReturn(java.util.Optional.empty());
        decide(valid,"KNOWLEDGE_MANAGE",USER.toString()).andExpect(status().isOk()).andExpect(jsonPath("$.reasonCode").value("NOT_AVAILABLE"));
        decide(null,"RAG_READ_PUBLIC",null).andExpect(status().isUnauthorized());
        decide(token("access","event-service","ai-service","event:access-decision"),"RAG_READ_PUBLIC",null).andExpect(status().isUnauthorized());
        decide(token("service","other","ai-service","event:access-decision"),"RAG_READ_PUBLIC",null).andExpect(status().isUnauthorized());
        decide(token("service","event-service","other","event:access-decision"),"RAG_READ_PUBLIC",null).andExpect(status().isUnauthorized());
        decide(token("service","event-service","ai-service","other"),"RAG_READ_PUBLIC",null).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/events").header("Authorization", "Bearer " + valid)).andExpect(status().isUnauthorized());
    }
    @Test void hiddenAndUnknownMatch() throws Exception {
        var lookup = new com.prestigeplanner.event.repository.EventRepositoryCustomImpl(events,null,null,null,null,null,null,null,null);
        org.mockito.Mockito.when(events.publicById(EVENT)).thenAnswer(inv -> lookup.publicById(EVENT));
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        String expected = null;
        for (var state : new com.prestigeplanner.event.entity.EventStatus[]{com.prestigeplanner.event.entity.EventStatus.DRAFT,com.prestigeplanner.event.entity.EventStatus.CANCELLED,com.prestigeplanner.event.entity.EventStatus.COMPLETED,com.prestigeplanner.event.entity.EventStatus.DRAFT}) {
            org.mockito.Mockito.when(events.findById(EVENT)).thenReturn(java.util.Optional.of(com.prestigeplanner.event.entity.Event.builder().status(state).approved(false).build()));
            var node = (com.fasterxml.jackson.databind.node.ObjectNode)mapper.readTree(decide(token("service","event-service","ai-service","event:access-decision"),"RAG_READ_PUBLIC",null).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
            org.junit.jupiter.api.Assertions.assertFalse(node.get("allowed").asBoolean());
            org.junit.jupiter.api.Assertions.assertEquals("NOT_AVAILABLE", node.get("reasonCode").asText());
            org.junit.jupiter.api.Assertions.assertTrue(node.get("ownerRef").isNull()); node.remove("checkedAt");
            if (expected == null) expected = node.toString(); else org.junit.jupiter.api.Assertions.assertEquals(expected,node.toString());
        }
        org.mockito.Mockito.when(events.findById(EVENT)).thenReturn(java.util.Optional.empty());
        var node = (com.fasterxml.jackson.databind.node.ObjectNode)mapper.readTree(decide(token("service","event-service","ai-service","event:access-decision"),"RAG_READ_PUBLIC",null).andReturn().getResponse().getContentAsString()); node.remove("checkedAt");
        org.junit.jupiter.api.Assertions.assertEquals(expected,node.toString());
    }
    @ParameterizedTest
    @EnumSource(EventStatus.class)
    void copilotAllowsOwnerInAnyStatus(EventStatus eventStatus) throws Exception {
        Instant updatedAt = Instant.parse("2026-11-18T10:00:00Z");
        var event = Event.builder().id(EVENT).organizerId(USER).status(eventStatus).updatedAt(updatedAt).build();
        when(events.findById(EVENT)).thenReturn(Optional.of(event));

        decide(token("service", "event-service", "ai-service", "event:access-decision"),
                "COPILOT_CONTEXT", USER.toString())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.eventId").value(EVENT.toString()))
                .andExpect(jsonPath("$.action").value("COPILOT_CONTEXT"))
                .andExpect(jsonPath("$.allowed").value(true))
                .andExpect(jsonPath("$.reasonCode").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.visibility").value("NOT_PUBLIC"))
                .andExpect(jsonPath("$.ownerRef").value(USER.toString()))
                .andExpect(jsonPath("$.revision").value(updatedAt.toString()))
                .andExpect(jsonPath("$.checkedAt").isString());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void copilotDeniesOtherOrganizerOrMissingEvent(boolean eventExists) throws Exception {
        var event = Event.builder().id(EVENT).organizerId(USER).build();
        when(events.findById(EVENT)).thenReturn(eventExists ? Optional.of(event) : Optional.empty());

        decide(token("service", "event-service", "ai-service", "event:access-decision"),
                "COPILOT_CONTEXT", UUID.randomUUID().toString())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.allowed").value(false))
                .andExpect(jsonPath("$.reasonCode").value(eventExists ? "NOT_OWNER" : "NOT_AVAILABLE"))
                .andExpect(jsonPath("$.visibility").value("NOT_PUBLIC"))
                .andExpect(jsonPath("$.ownerRef").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.revision").value("0"));
    }

    @Test void copilotRequiresActor() throws Exception {
        String valid = token("service", "event-service", "ai-service", "event:access-decision");
        decide(valid, "COPILOT_CONTEXT", null)
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        decide(valid, "KNOWLEDGE_MANAGE", null).andExpect(status().isUnprocessableEntity());
        verifyNoInteractions(events);
    }

    @ParameterizedTest
    @ValueSource(strings = {"null", "\"\"", "\" \"", "123", "true", "{}", "[]"})
    void copilotRejectsInvalidActor(String actorJson) throws Exception {
        String valid = token("service", "event-service", "ai-service", "event:access-decision");
        postDecision(valid, """
                {"eventId":"%s","action":"COPILOT_CONTEXT","actingUserRef":%s}
                """.formatted(EVENT, actorJson))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        verifyNoInteractions(events);
    }

    private static String token(String type, String audience, String subject, String scope) throws Exception {
        JWTClaimsSet claims = new JWTClaimsSet.Builder().issuer(ISSUER).subject(subject).audience(audience).issueTime(new Date()).expirationTime(new Date(System.currentTimeMillis()+60000)).claim("typ",type).claim("scope",scope).build();
        SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(KEY.getKeyID()).build(),claims);
        jwt.sign(new RSASSASigner(KEY)); return jwt.serialize();
    }
}
