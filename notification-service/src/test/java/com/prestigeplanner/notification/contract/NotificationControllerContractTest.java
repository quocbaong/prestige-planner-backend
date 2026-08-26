package com.prestigeplanner.notification.contract;

import com.prestigeplanner.notification.dto.BroadcastPageResponse;
import com.prestigeplanner.notification.dto.NotificationResponse;
import com.prestigeplanner.notification.service.BroadcastService;
import com.prestigeplanner.notification.service.NotificationQueryService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.assertj.core.api.Assertions.assertThat;

import com.prestigeplanner.notification.config.SecurityConfig;
import com.prestigeplanner.notification.controller.BroadcastController;
import com.prestigeplanner.notification.controller.NotificationController;

@WebMvcTest({NotificationController.class, BroadcastController.class})
@Import(SecurityConfig.class)
class NotificationControllerContractTest {
    @Autowired MockMvc mvc;
    @MockBean NotificationQueryService notifications;
    @MockBean BroadcastService broadcasts;
    @MockBean JwtDecoder jwtDecoder;

    private static final UUID USER_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID OTHER_USER_ID = UUID.fromString("22222222-2222-2222-2222-222222222222");

    private static SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor user() {
        return jwt().jwt(token -> token.subject(USER_ID.toString()).claim("userId", USER_ID.toString()))
                .authorities(new SimpleGrantedAuthority("ROLE_ATTENDEE"));
    }

    private static SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor admin() {
        return jwt().jwt(token -> token.subject(USER_ID.toString()).claim("userId", USER_ID.toString()))
                .authorities(new SimpleGrantedAuthority("ROLE_ADMIN"));
    }

    @Test
    void notificationListUsesAuthenticatedUserAndOpenApiFieldNames() throws Exception {
        UUID notificationId = UUID.randomUUID();
        when(notifications.list(USER_ID)).thenReturn(List.of(NotificationResponse.builder()
                .id(notificationId).type("approval").title("Confirmed").description("Ticket ready")
                .time("1 phút trước").date("26 Th8, 2026").unread(true).isNew(true).build()));

        mvc.perform(get("/api/v1/notifications").with(user()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(notificationId.toString()))
                .andExpect(jsonPath("$[0].type").value("approval"))
                .andExpect(jsonPath("$[0].title").value("Confirmed"))
                .andExpect(jsonPath("$[0].description").value("Ticket ready"))
                .andExpect(jsonPath("$[0].unread").value(true))
                .andExpect(jsonPath("$[0].isNew").value(true))
                .andExpect(jsonPath("$[0].new").doesNotExist());
        verify(notifications).list(USER_ID);
    }

    @Test
    void readAndReadAllAreScopedToJwtUser() throws Exception {
        UUID notificationId = UUID.randomUUID();
        when(notifications.markRead(USER_ID, notificationId)).thenReturn(true);
        when(notifications.markRead(OTHER_USER_ID, notificationId)).thenReturn(false);

        mvc.perform(post("/api/v1/notifications/{id}/read", notificationId).with(user()))
                .andExpect(status().isOk());
        mvc.perform(post("/api/v1/notifications/read-all").with(user()))
                .andExpect(status().isOk());
        verify(notifications).markAllRead(USER_ID);

        // A row belonging to another user is never treated as readable.
        mvc.perform(post("/api/v1/notifications/{id}/read", notificationId)
                        .with(jwt().jwt(token -> token.subject(OTHER_USER_ID.toString())
                                .claim("userId", OTHER_USER_ID.toString()))
                                .authorities(new SimpleGrantedAuthority("ROLE_ATTENDEE"))))
                .andExpect(status().isNotFound());
        verify(notifications).markRead(OTHER_USER_ID, notificationId);
    }

    @Test
    void anonymousCannotReadNotifications() throws Exception {
        mvc.perform(get("/api/v1/notifications"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void onlyAdminCanReadOrSendBroadcast() throws Exception {
        when(broadcasts.page()).thenReturn(BroadcastPageResponse.builder()
                .history(List.of()).stats(BroadcastPageResponse.WeeklyPerformanceDTO.builder()
                        .totalReach("0").avgOpenRate("0.0%").build()).build());

        mvc.perform(get("/api/v1/admin/broadcast").with(user()))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/admin/broadcast").with(user())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"Maintenance\",\"type\":\"SYSTEM\",\"target\":\"all\",\"body\":\"Soon\"}"))
                .andExpect(status().isForbidden());

        mvc.perform(get("/api/v1/admin/broadcast").with(admin()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.history").isArray())
                .andExpect(jsonPath("$.stats.avgOpenRate").value("0.0%"));
        mvc.perform(post("/api/v1/admin/broadcast").with(admin())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"Maintenance\",\"type\":\"SYSTEM\",\"target\":\"all\",\"body\":\"Soon\"}"))
                .andExpect(status().isOk());
        verify(broadcasts).send(any(), eq(USER_ID));
    }

    @Test
    void openApiDeclaresTheSamePhase8PathsAndResponseFields() throws Exception {
        Path contract = Path.of("..", "contracts", "openapi", "notification-service.yaml");
        assertThat(Files.exists(contract)).isTrue();
        String yaml = Files.readString(contract);
        assertThat(yaml).contains(
                "/api/v1/notifications:",
                "/api/v1/notifications/{id}/read:",
                "/api/v1/notifications/read-all:",
                "/api/v1/admin/broadcast:",
                "id: {type: string, format: uuid}",
                "unread: {type: boolean}",
                "isNew: {type: boolean}");
    }
}
