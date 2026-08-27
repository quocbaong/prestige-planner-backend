package com.prestigeplanner.notification.contract;

import com.prestigeplanner.notification.controller.NotificationSettingController;
import com.prestigeplanner.notification.config.SecurityConfig;
import com.prestigeplanner.notification.service.NotificationSettingService;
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

@WebMvcTest(NotificationSettingController.class)
@Import(SecurityConfig.class)
class NotificationSettingAuthorizationTest {
    @Autowired MockMvc mvc;
    @MockBean NotificationSettingService settings;
    @MockBean JwtDecoder jwtDecoder;

    @Test
    void onlyAdminCanReadNotificationSettings() throws Exception {
        when(settings.findOwned()).thenReturn(Map.of());
        mvc.perform(get("/api/v1/admin/settings/notification").with(jwt()
                        .authorities(new SimpleGrantedAuthority("ROLE_ATTENDEE"))
                        .jwt(j -> j.claim("role", "ATTENDEE"))))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/admin/settings/notification").with(jwt()
                        .authorities(new SimpleGrantedAuthority("ROLE_ADMIN"))
                        .jwt(j -> j.claim("role", "ADMIN"))))
                .andExpect(status().isOk());
    }
}
