package com.prestigeplanner.auth.unit;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.prestigeplanner.auth.config.SecurityConfig;
import com.prestigeplanner.auth.controller.ServiceTokenController;
import com.prestigeplanner.auth.service.ServiceTokenService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(ServiceTokenController.class)
@Import(SecurityConfig.class)
class ServiceTokenSecurityTest {
    @Autowired MockMvc mvc;
    @MockBean ServiceTokenService service;
    @MockBean JwtDecoder decoder;

    @Test
    void clientCredentialsEndpointDoesNotRequireUserJwt() throws Exception {
        when(service.issue(anyString(), anyString(), anyString(), isNull())).thenReturn("test-token");
        when(service.ttl()).thenReturn(300L);
        mvc.perform(post("/api/v1/internal/service-tokens").contentType("application/json")
                .content("{\"grant_type\":\"client_credentials\",\"client_id\":\"ai-service\",\"client_secret\":\"secret\",\"audience\":\"chat-service\"}"))
                .andExpect(status().isOk());
    }
}
