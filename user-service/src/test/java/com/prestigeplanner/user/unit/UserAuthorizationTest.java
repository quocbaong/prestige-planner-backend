package com.prestigeplanner.user.unit;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.prestigeplanner.user.config.SecurityConfig;
import com.prestigeplanner.user.controller.FeedbackController;
import com.prestigeplanner.user.dto.request.*;
import com.prestigeplanner.user.dto.response.*;
import com.prestigeplanner.user.service.FeedbackService;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

@WebMvcTest(FeedbackController.class)
@Import(SecurityConfig.class)
class UserAuthorizationTest {
    @Autowired MockMvc mvc;
    @MockBean FeedbackService feedback;
    @MockBean JwtDecoder decoder;

    @Test
    void unauthenticatedIs401() throws Exception {
        mvc.perform(get("/api/v1/admin/feedback")).andExpect(status().isUnauthorized());
    }

    @ParameterizedTest
    @ValueSource(strings = {"ORGANIZER", "ATTENDEE"})
    void nonAdminRolesAre403ForReadAndWrite(String role) throws Exception {
        var identity = jwt().authorities(new SimpleGrantedAuthority("ROLE_" + role));
        mvc.perform(get("/api/v1/admin/feedback").with(identity)).andExpect(status().isForbidden());
        mvc.perform(
                        post("/api/v1/admin/feedback/action")
                                .with(jwt().authorities(new SimpleGrantedAuthority("ROLE_" + role)))
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        "{\"feedbackId\":\"11111111-1111-1111-1111-111111111111\",\"actionType\":\"APPROVE\"}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void adminCanReadAndWriteFeedback() throws Exception {
        when(feedback.page())
                .thenReturn(
                        new FeedbackPageResponse(null, List.of(), List.of(), List.of(), List.of()));
        mvc.perform(
                        get("/api/v1/admin/feedback")
                                .with(jwt().authorities(new SimpleGrantedAuthority("ROLE_ADMIN"))))
                .andExpect(status().isOk());
        mvc.perform(
                        post("/api/v1/admin/feedback/action")
                                .with(jwt().authorities(new SimpleGrantedAuthority("ROLE_ADMIN")))
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        "{\"feedbackId\":\"11111111-1111-1111-1111-111111111111\",\"actionType\":\"REPLY\",\"replyText\":\"ok\"}"))
                .andExpect(status().isOk());
    }
}
