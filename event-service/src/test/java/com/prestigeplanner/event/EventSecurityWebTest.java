package com.prestigeplanner.event;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = {EventController.class, EventAuxController.class},
        properties = "spring.security.oauth2.resourceserver.jwt.jwk-set-uri=http://localhost:9999/jwks")
@Import(SecurityConfig.class)
class EventSecurityWebTest {
    @Autowired MockMvc mvc;
    @MockBean EventApplicationService service;

    @Test
    void publicEventsDoNotRequireAuthentication() throws Exception {
        EventDtos.PageResponse page = new EventDtos.PageResponse(); page.content=List.of();
        when(service.publicPage(any(),any(Integer.class),any(Integer.class))).thenReturn(page);
        mvc.perform(get("/api/v1/events").accept(MediaType.APPLICATION_JSON)).andExpect(status().isOk());
    }

    @Test
    void organizerRouteRejectsAttendeeAndAcceptsOwnerRole() throws Exception {
        UUID userId=UUID.randomUUID(); when(service.ownerEvents(userId)).thenReturn(List.of());
        mvc.perform(get("/api/v1/organizer/events").with(jwt().jwt(j->j.claim("userId",userId.toString())).authorities(new SimpleGrantedAuthority("ROLE_ATTENDEE"))))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/organizer/events").with(jwt().jwt(j->j.claim("userId",userId.toString())).authorities(new SimpleGrantedAuthority("ROLE_ORGANIZER"))))
                .andExpect(status().isOk());
    }

    @Test
    void adminRouteRequiresAdminRole() throws Exception {
        when(service.adminEvents(null)).thenReturn(List.of());
        mvc.perform(get("/api/v1/admin/events").with(jwt().authorities(new SimpleGrantedAuthority("ROLE_ORGANIZER"))))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/admin/events").with(jwt().authorities(new SimpleGrantedAuthority("ROLE_ADMIN"))))
                .andExpect(status().isOk());
    }

    @Test
    void invalidCreateReturnsCompatibleValidationEnvelope() throws Exception {
        UUID userId=UUID.randomUUID();
        mvc.perform(post("/api/v1/organizer/events").contentType(MediaType.APPLICATION_JSON).content("{}")
                        .with(jwt().jwt(j->j.claim("userId",userId.toString())).authorities(new SimpleGrantedAuthority("ROLE_ORGANIZER"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("EVENT_VALIDATION_FAILED"))
                .andExpect(jsonPath("$.correlationId").exists());
    }
}
