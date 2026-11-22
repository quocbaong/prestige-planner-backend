package com.prestigeplanner.auth.unit;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.auth.config.SecurityConfig;
import com.prestigeplanner.auth.controller.AdminUserController;
import com.prestigeplanner.auth.dto.request.LoginRequest;
import com.prestigeplanner.auth.entity.Credential;
import com.prestigeplanner.auth.entity.RefreshSession;
import com.prestigeplanner.auth.repository.*;
import com.prestigeplanner.auth.service.*;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

@WebMvcTest(AdminUserController.class)
@Import(SecurityConfig.class)
class AdminStatusTest {
    @Autowired MockMvc mvc;
    @MockBean AuthApplicationService auth;
    @MockBean JwtDecoder decoder;
    private final CredentialRepository credentials = mock(CredentialRepository.class);
    private final RefreshSessionRepository sessions = mock(RefreshSessionRepository.class);
    private final LoginAuditRepository audits = mock(LoginAuditRepository.class);
    private final AuthOutboxRepository outbox = mock(AuthOutboxRepository.class);
    private final PasswordEncoder passwords = mock(PasswordEncoder.class);
    private final AuthApplicationService service = new AuthApplicationService(credentials, sessions, audits,
            outbox, passwords, mock(JwtKeyService.class), new ObjectMapper(),
            TransactionOperations.withoutTransaction(), mock(RestClient.class), mock(RestClient.class), "token", 604800);

    @Test void lockAndUnlockPublishStatus() {
        UUID id = UUID.randomUUID();
        when(credentials.byId(id)).thenReturn(Optional.of(new Credential(id, "a@example.test", "hash", "ATTENDEE", true, true, "An")));
        UUID admin = UUID.randomUUID();
        assertThat(service.changeStatus(admin, id, "LOCKED")).isEqualTo("LOCKED");
        verify(credentials).setActive(id, false);
        verify(sessions).revokeUser(id);
        verify(outbox).append(any(), eq("UserStatusChanged"), eq(id), argThat(json -> json.contains("\"status\":\"LOCKED\"") && json.contains(id.toString())));
        assertThat(service.changeStatus(admin, id, "ACTIVE")).isEqualTo("ACTIVE");
        verify(credentials).setActive(id, true);
        verify(outbox).append(any(), eq("UserStatusChanged"), eq(id), argThat(json -> json.contains("\"status\":\"ACTIVE\"")));
        verify(sessions, times(1)).revokeUser(id);
    }

    @Test void rejectsInvalidUnknownAdminAndSelf() {
        UUID id = UUID.randomUUID();
        assertStatus(() -> service.changeStatus(UUID.randomUUID(), id, "OTHER"), HttpStatus.BAD_REQUEST, null);
        assertStatus(() -> service.changeStatus(UUID.randomUUID(), id, "LOCKED"), HttpStatus.NOT_FOUND, null);
        when(credentials.byId(id)).thenReturn(Optional.of(new Credential(id, "a@example.test", "hash", "ADMIN", true, true, "An")));
        assertStatus(() -> service.changeStatus(UUID.randomUUID(), id, "LOCKED"), HttpStatus.CONFLICT, "Không thể khóa tài khoản quản trị viên");
        assertStatus(() -> service.changeStatus(id, id, "LOCKED"), HttpStatus.CONFLICT, "Không thể tự khóa tài khoản của mình");
        verifyNoInteractions(sessions, outbox);
    }

    @Test void lockedLoginAndRefreshAreRefused() {
        UUID id = UUID.randomUUID();
        Credential locked = new Credential(id, "a@example.test", "hash", "ATTENDEE", true, false, "An");
        when(credentials.byEmail(locked.getEmail())).thenReturn(Optional.of(locked));
        when(passwords.matches("password", "hash")).thenReturn(true);
        assertStatus(() -> service.login(new LoginRequest(locked.getEmail(), "password", false)), HttpStatus.FORBIDDEN,
                "Tài khoản đã bị khóa. Vui lòng liên hệ quản trị viên.");
        verify(audits).record(locked.getEmail(), id, false);
        RefreshSession session = new RefreshSession();
        session.setUserId(id);
        when(sessions.validSession(anyString(), eq("refresh"))).thenReturn(Optional.of(session));
        when(credentials.byId(id)).thenReturn(Optional.of(locked));
        assertStatus(() -> service.refresh("refresh"), HttpStatus.UNAUTHORIZED, "Tài khoản đã bị khóa");
        when(sessions.validSession(anyString(), eq("refresh"))).thenReturn(Optional.empty());
        when(credentials.lockedForRefreshToken(anyString(), eq("refresh"))).thenReturn(true);
        assertStatus(() -> service.refresh("refresh"), HttpStatus.UNAUTHORIZED, "Tài khoản đã bị khóa");
        verify(sessions, never()).revokeToken(anyString(), anyString());
    }

    @Test void endpointUsesJwtIdentityAndRejectsNonAdmin() throws Exception {
        UUID id = UUID.randomUUID(), admin = UUID.randomUUID();
        when(auth.changeStatus(admin, id, "LOCKED")).thenReturn("LOCKED");
        mvc.perform(patch("/api/v1/admin/users/{id}/status", id)
                .with(jwt().jwt(j -> j.claim("userId", admin.toString())).authorities(new SimpleGrantedAuthority("ROLE_ADMIN")))
                .contentType("application/json").content("{\"status\":\"LOCKED\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("LOCKED"));
        verify(auth).changeStatus(admin, id, "LOCKED");
        mvc.perform(patch("/api/v1/admin/users/{id}/status", id)
                .with(jwt().authorities(new SimpleGrantedAuthority("ROLE_ATTENDEE")))
                .contentType("application/json").content("{\"status\":\"LOCKED\"}"))
                .andExpect(status().isForbidden());
        verifyNoMoreInteractions(auth);
    }

    private static void assertStatus(Runnable action, HttpStatus status, String reason) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(ResponseStatusException.class, e -> {
            assertThat(e.getStatusCode()).isEqualTo(status);
            if (reason != null) assertThat(e.getReason()).isEqualTo(reason);
        });
    }
}
