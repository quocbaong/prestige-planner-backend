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
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
@WebMvcTest(AiAuthorizationIntentController.class)
@Import(SecurityConfig.class)
class DelegatedGrantSecurityTest {
    @Autowired MockMvc mvc; @MockBean JwtDecoder decoder; @MockBean JwtKeyService keys; @MockBean AiAuthorizationIntentService service;
    void request(String type,String subject,String scope,int expected) throws Exception {
        var jwt=Jwt.withTokenValue("test").header("alg","RS256").subject(subject).audience(List.of("auth-service")).claim("typ",type).claim("scope",scope).issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(60)).build();
        when(decoder.decode("test")).thenReturn(jwt);
        var result=mvc.perform(post("/api/v1/internal/ai-authorizations/00000000-0000-0000-0000-000000000001/grants").header("Authorization","Bearer test").contentType("application/json").content("{\"runId\":\"run\",\"audience\":\"order-service\",\"scopes\":[\"order:read\"]}")).andExpect(status().is(expected));
        if (expected==200) result.andExpect(header().string("Cache-Control","no-store"));
    }
    @Test void onlyAiServiceWithScopeCanIssue() throws Exception {
        when(service.grant(any(),any(),any(),anyList(),any())).thenReturn(new AiAuthorizationIntentService.Grant("test-grant",Instant.now().plusSeconds(30)));
        request("service","ai-service","auth:ai-grant:issue",200);
        request("service","chat-service","auth:ai-grant:issue",403);
        request("service","ai-service","other",403);
        request("delegated_access","ai-service","auth:ai-grant:issue",401);
    }
}
