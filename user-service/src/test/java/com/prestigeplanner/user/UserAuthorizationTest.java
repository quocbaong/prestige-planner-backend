package com.prestigeplanner.user;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(FeedbackController.class)
@Import(SecurityConfig.class)
class UserAuthorizationTest {
    @Autowired MockMvc mvc; @MockBean JdbcTemplate jdbc; @MockBean JwtDecoder decoder;
    @Test void unauthenticatedIs401() throws Exception {mvc.perform(get("/api/v1/admin/feedback")).andExpect(status().isUnauthorized());}
    @ParameterizedTest @ValueSource(strings={"ORGANIZER","ATTENDEE"})
    void nonAdminRolesAre403ForReadAndWrite(String role)throws Exception{
        var identity=jwt().authorities(new SimpleGrantedAuthority("ROLE_"+role));
        mvc.perform(get("/api/v1/admin/feedback").with(identity)).andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/admin/feedback/action").with(jwt().authorities(new SimpleGrantedAuthority("ROLE_"+role)))
                .contentType(MediaType.APPLICATION_JSON).content("{\"feedbackId\":\"11111111-1111-1111-1111-111111111111\",\"actionType\":\"APPROVE\"}"))
                .andExpect(status().isForbidden());
    }
    @Test void adminCanReadAndWriteFeedback()throws Exception{
        when(jdbc.query(anyString(),any(org.springframework.jdbc.core.RowMapper.class))).thenReturn(List.of());
        when(jdbc.update(startsWith("update feedbacks"),any(),any(),any(UUID.class))).thenReturn(1);
        mvc.perform(get("/api/v1/admin/feedback").with(jwt().authorities(new SimpleGrantedAuthority("ROLE_ADMIN")))).andExpect(status().isOk());
        mvc.perform(post("/api/v1/admin/feedback/action").with(jwt().authorities(new SimpleGrantedAuthority("ROLE_ADMIN")))
                .contentType(MediaType.APPLICATION_JSON).content("{\"feedbackId\":\"11111111-1111-1111-1111-111111111111\",\"actionType\":\"REPLY\",\"replyText\":\"ok\"}"))
                .andExpect(status().isOk());
    }
}