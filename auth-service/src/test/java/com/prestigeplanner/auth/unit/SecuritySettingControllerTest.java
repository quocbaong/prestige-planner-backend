package com.prestigeplanner.auth.unit;

import com.prestigeplanner.auth.controller.SecuritySettingController;
import com.prestigeplanner.auth.config.SecurityConfig;
import com.prestigeplanner.auth.service.SecuritySettingService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.context.annotation.Import;

import java.util.Map;
import java.util.UUID;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(SecuritySettingController.class)
@Import(SecurityConfig.class)
class SecuritySettingControllerTest {
    @Autowired MockMvc mvc;
    @MockBean SecuritySettingService settings;
    @MockBean JwtDecoder jwtDecoder;

    @Test
    void gatewayAdminIdentityIsRequired() throws Exception {
        UUID adminId = UUID.fromString("11111111-1111-1111-1111-111111111111");
        mvc.perform(get("/api/v1/admin/settings/security"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTHENTICATION_REQUIRED"))
                .andExpect(jsonPath("$.correlationId").isNotEmpty())
                .andExpect(jsonPath("$.details").isArray());

        when(settings.findOwned()).thenReturn(Map.of("security.sessionTimeout", "30"));
        mvc.perform(get("/api/v1/admin/settings/security")
                        .with(jwt().jwt(token -> token.subject("admin@example.com")
                                .claim("userId", "11111111-1111-1111-1111-111111111111")
                                .claim("role", "ADMIN"))
                                .authorities(new SimpleGrantedAuthority("ROLE_ADMIN"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$['security.sessionTimeout']").value("30"));

        when(settings.update(Map.of("security.sessionTimeout", "45"), adminId))
                .thenReturn(Map.of("security.sessionTimeout", "45"));
        mvc.perform(post("/api/v1/admin/settings/security")
                        .contentType(APPLICATION_JSON)
                        .content("{\"security.sessionTimeout\":\"45\"}")
                        .with(jwt().jwt(token -> token.subject("admin@example.com")
                                        .claim("userId", adminId.toString())
                                        .claim("role", "ADMIN"))
                                .authorities(new SimpleGrantedAuthority("ROLE_ADMIN"))))
                .andExpect(status().isOk());
        verify(settings).update(Map.of("security.sessionTimeout", "45"), adminId);
    }
}
