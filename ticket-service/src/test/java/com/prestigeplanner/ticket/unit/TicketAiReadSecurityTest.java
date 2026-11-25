package com.prestigeplanner.ticket.unit;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.nimbusds.jose.*;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.*;
import com.prestigeplanner.ticket.config.*;
import com.prestigeplanner.ticket.controller.TicketAiReadController;
import com.prestigeplanner.ticket.repository.TicketRepository;
import com.sun.net.httpserver.HttpServer;
import jakarta.persistence.EntityManager;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(controllers=TicketAiReadController.class, properties="prestigeplanner.ticket.persistence-enabled=true")
@Import({SecurityConfig.class, ServiceTokenFilter.class})
class TicketAiReadSecurityTest {
    static final String ISSUER="https://issuer.example", SUBJECT="00000000-0000-0000-0000-000000000001";
    static final RSAKey KEY; static final HttpServer SERVER; static final AtomicBoolean ACTIVE = new AtomicBoolean(true); static final AtomicInteger CHECKS = new AtomicInteger();
    static final AtomicReference<String> INTROSPECT_SUBJECT = new AtomicReference<>(SUBJECT);
    static {
        try {
            KEY=new RSAKeyGenerator(2048).keyID("test").generate(); SERVER=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
            SERVER.createContext("/jwks", e -> send(e,"{\"keys\":["+KEY.toPublicJWK().toJSONString()+"]}"));
            SERVER.createContext("/api/v1/internal/service-tokens", e -> send(e,"{\"access_token\":\"test\",\"token_type\":\"Bearer\",\"expires_in\":300}"));
            SERVER.createContext("/api/v1/internal/ai-authorizations/introspect", e -> { CHECKS.incrementAndGet(); send(e,"{\"active\":"+ACTIVE.get()+",\"subjectRef\":\""+INTROSPECT_SUBJECT.get()+"\",\"accessVersion\":1,\"expiresAt\":\"2099-01-01T00:00:00Z\"}"); });
            SERVER.start();
        } catch(Exception e) { throw new ExceptionInInitializerError(e); }
    }
    static void send(com.sun.net.httpserver.HttpExchange e,String body) throws java.io.IOException { byte[] data=body.getBytes(StandardCharsets.UTF_8); e.sendResponseHeaders(200,data.length); try(var o=e.getResponseBody()){o.write(data);} }
    @DynamicPropertySource static void properties(DynamicPropertyRegistry r) {
        String base="http://127.0.0.1:"+SERVER.getAddress().getPort();
        r.add("spring.security.oauth2.resourceserver.jwt.jwk-set-uri",()->base+"/jwks"); r.add("spring.security.oauth2.resourceserver.jwt.issuer-uri",()->ISSUER);
        r.add("prestigeplanner.ticket.auth-internal-url",()->base); r.add("prestigeplanner.ticket.service-client-secret",()->"test-secret");
    }
    @AfterAll static void stop(){SERVER.stop(0);}
    @Autowired MockMvc mvc; @MockBean EntityManager em; @MockBean TicketRepository tickets;
    static String token(String type,String subject,String audience,String scope,boolean grant,boolean expired) throws Exception {
        var b=new JWTClaimsSet.Builder().issuer(ISSUER).subject(subject).audience(audience).issueTime(new Date(System.currentTimeMillis()-(expired?120000:1000))).expirationTime(new Date(System.currentTimeMillis()+(expired?-60000:50000))).claim("typ",type);
        if(grant) b.claim("act","ai-service").claim("scopes",List.of(scope)).claim("run_id","run").claim("authorization_ref",UUID.randomUUID().toString()).jwtID(UUID.randomUUID().toString()); else b.claim("scope",scope);
        var jwt=new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(KEY.getKeyID()).build(),b.build()); jwt.sign(new RSASSASigner(KEY)); return jwt.serialize();
    }
    @Test void requiresBothTokensAndIntrospectsEveryRead() throws Exception {
        String service=token("service","ai-service","ticket-service","ticket:ai-read",false,false);
        String grant=token("delegated_access",SUBJECT,"ticket-service","ticket:read",true,false);
        String path="/api/v1/internal/ai-read/tickets/search";
        mvc.perform(post(path).header("X-Service-Token","local-ticket-token").contentType("application/json").content("{}")).andExpect(status().isUnauthorized());
        mvc.perform(post(path).header("Authorization","Bearer "+service).contentType("application/json").content("{}")).andExpect(status().isUnauthorized());
        for(String wrong : List.of(token("access","ai-service","ticket-service","ticket:ai-read",false,false), token("service","other","ticket-service","ticket:ai-read",false,false), token("service","ai-service","order-service","ticket:ai-read",false,false), token("service","ai-service","ticket-service","ticket:ai-read",false,true)))
            mvc.perform(post(path).header("Authorization","Bearer "+wrong).header("X-AI-Execution-Grant",grant).contentType("application/json").content("{}")).andExpect(status().isUnauthorized());
        String wrongScope=token("service","ai-service","ticket-service","ticket:ai-ownership",false,false);
        mvc.perform(post(path).header("Authorization","Bearer "+wrongScope).header("X-AI-Execution-Grant",grant).contentType("application/json").content("{}")).andExpect(status().isForbidden());
        for(String invalid : List.of(token("access",SUBJECT,"ticket-service","ticket:read",true,false),token("delegated_access",SUBJECT,"order-service","ticket:read",true,false),token("delegated_access",SUBJECT,"ticket-service","order:read",true,false),token("delegated_access",SUBJECT,"ticket-service","ticket:read",true,true)))
            mvc.perform(post(path).header("Authorization","Bearer "+service).header("X-AI-Execution-Grant",invalid).contentType("application/json").content("{}")).andExpect(status().isUnauthorized());
        ACTIVE.set(false); mvc.perform(post(path).header("Authorization","Bearer "+service).header("X-AI-Execution-Grant",grant).contentType("application/json").content("{}")).andExpect(status().isUnauthorized());
        ACTIVE.set(true); INTROSPECT_SUBJECT.set(UUID.randomUUID().toString());
        try { mvc.perform(post(path).header("Authorization","Bearer "+service).header("X-AI-Execution-Grant",grant).contentType("application/json").content("{}")).andExpect(status().isUnauthorized()); }
        finally { INTROSPECT_SUBJECT.set(SUBJECT); }
        int before=CHECKS.get();
        // A valid grant reaches controller input validation on each request.
        for(int i=0;i<2;i++) mvc.perform(post(path).header("Authorization","Bearer "+service).header("X-AI-Execution-Grant",grant).contentType("application/json").content("{\"limit\":11}")).andExpect(status().isBadRequest());
        Assertions.assertEquals(before+2,CHECKS.get());
    }
    @Test void ownershipNeedsItsOwnServiceScopeAndNoGrant() throws Exception {
        String path="/api/v1/internal/ai-read/tickets/ownership-checks"; String body="{\"subjectId\":\""+SUBJECT+"\",\"ids\":[\""+UUID.randomUUID()+"\"]}";
        mvc.perform(post(path).header("X-Service-Token","local-ticket-token").contentType("application/json").content(body)).andExpect(status().isUnauthorized());
        for(String wrong : List.of(token("access","ai-service","ticket-service","ticket:ai-ownership",false,false),token("service","other","ticket-service","ticket:ai-ownership",false,false),token("service","ai-service","order-service","ticket:ai-ownership",false,false)))
            mvc.perform(post(path).header("Authorization","Bearer "+wrong).contentType("application/json").content(body)).andExpect(status().isUnauthorized());
        String wrongScope=token("service","ai-service","ticket-service","ticket:ai-read",false,false);
        mvc.perform(post(path).header("Authorization","Bearer "+wrongScope).contentType("application/json").content(body)).andExpect(status().isForbidden());
        String good=token("service","ai-service","ticket-service","ticket:ai-ownership",false,false); int before=CHECKS.get();
        mvc.perform(post(path).header("Authorization","Bearer "+good).contentType("application/json").content(body)).andExpect(status().isOk()); Assertions.assertEquals(before,CHECKS.get());
    }
}

