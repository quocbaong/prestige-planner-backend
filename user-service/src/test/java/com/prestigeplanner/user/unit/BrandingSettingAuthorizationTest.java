package com.prestigeplanner.user.unit;

import com.prestigeplanner.user.controller.BrandingSettingController;
import com.prestigeplanner.user.config.SecurityConfig;
import com.prestigeplanner.user.service.BrandingSettingService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.context.annotation.Import;

import java.util.Map;

import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(BrandingSettingController.class)
@Import(SecurityConfig.class)
class BrandingSettingAuthorizationTest {
    @Autowired MockMvc mvc;
    @MockBean BrandingSettingService settings;
    @MockBean JwtDecoder jwtDecoder;

    @Test
    void onlyAdminCanReadBrandingSettings() throws Exception {
        when(settings.findOwned()).thenReturn(Map.of());
        mvc.perform(get("/api/v1/admin/settings/branding").with(jwt()
                        .authorities(new SimpleGrantedAuthority("ROLE_ORGANIZER"))
                        .jwt(j -> j.claim("role", "ORGANIZER"))))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/admin/settings/branding").with(jwt()
                        .authorities(new SimpleGrantedAuthority("ROLE_ADMIN"))
                        .jwt(j -> j.claim("role", "ADMIN"))))
                .andExpect(status().isOk());
    }
}
