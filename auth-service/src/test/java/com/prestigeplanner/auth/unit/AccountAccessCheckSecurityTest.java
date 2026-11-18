package com.prestigeplanner.auth.unit;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import com.prestigeplanner.auth.config.SecurityConfig;
import com.prestigeplanner.auth.controller.AccountAccessCheckController;
import com.prestigeplanner.auth.service.AccountAccessCheckService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.web.servlet.MockMvc;
import java.time.Instant;
import java.util.List;

@WebMvcTest(AccountAccessCheckController.class)
@Import(SecurityConfig.class)
class AccountAccessCheckSecurityTest {
    @Autowired MockMvc mvc;
    @MockBean JwtDecoder decoder;
    @MockBean AccountAccessCheckService service;

    private Jwt token(String typ, String audience, String subject, String scope) {
        var builder = Jwt.withTokenValue("test").header("alg", "RS256").subject(subject)
                .audience(List.of(audience)).claim("typ", typ).issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(300));
        if (scope != null) builder.claim("scope", scope);
        return builder.build();
    }
    private void expect(Jwt token, int status) throws Exception {
        when(decoder.decode("test")).thenReturn(token);
        mvc.perform(post("/api/v1/internal/account-access-checks").header("Authorization", "Bearer test")
                .contentType("application/json").content("{\"userId\":\"9f9452c0-877c-43e3-9185-7631bd830f27\"}"))
                .andExpect(status().is(status));
    }
    @Test void enforcesIdentityAndScope() throws Exception {
        when(service.check(any())).thenReturn(new AccountAccessCheckService.Result(true, null, Instant.now()));
        expect(token("service", "auth-service", "chat-service", "auth:account-check"), 200);
        expect(token("access", "auth-service", "chat-service", "auth:account-check"), 401);
        expect(token("service", "ai-service", "chat-service", "auth:account-check"), 401);
        expect(token("service", "auth-service", "ai-service", "auth:account-check"), 403);
        expect(token("service", "auth-service", "chat-service", null), 403);
    }
    @Test void rejectsUnknownFields() throws Exception {
        when(decoder.decode("test")).thenReturn(token("service", "auth-service", "chat-service", "auth:account-check"));
        mvc.perform(post("/api/v1/internal/account-access-checks").header("Authorization", "Bearer test")
                .contentType("application/json").content("{\"userId\":\"9f9452c0-877c-43e3-9185-7631bd830f27\",\"extra\":true}"))
                .andExpect(status().isBadRequest());
    }
}
