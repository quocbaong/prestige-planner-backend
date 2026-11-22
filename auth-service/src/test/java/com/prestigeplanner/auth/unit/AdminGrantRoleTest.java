package com.prestigeplanner.auth.unit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.auth.config.SecurityConfig;
import com.prestigeplanner.auth.controller.AdminUserController;
import com.prestigeplanner.auth.entity.Credential;
import com.prestigeplanner.auth.repository.AuthOutboxRepository;
import com.prestigeplanner.auth.repository.CredentialRepository;
import com.prestigeplanner.auth.repository.LoginAuditRepository;
import com.prestigeplanner.auth.repository.RefreshSessionRepository;
import com.prestigeplanner.auth.service.AuthApplicationService;
import com.prestigeplanner.auth.service.JwtKeyService;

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

import java.util.Optional;
import java.util.UUID;

/**
 * An admin promoting an ATTENDEE to VENDOR or ORGANIZER. Before this endpoint the "Duyệt làm VENDOR"
 * button only rewrote the admin's own screen and localStorage: the account never changed role.
 */
@WebMvcTest(AdminUserController.class)
@Import(SecurityConfig.class)
class AdminGrantRoleTest {
    @Autowired MockMvc mvc;
    @MockBean AuthApplicationService auth;
    @MockBean JwtDecoder jwtDecoder;

    private final CredentialRepository credentials = mock(CredentialRepository.class);
    private final RefreshSessionRepository sessions = mock(RefreshSessionRepository.class);
    private final AuthOutboxRepository outbox = mock(AuthOutboxRepository.class);
    private final AuthApplicationService service =
            new AuthApplicationService(
                    credentials,
                    sessions,
                    mock(LoginAuditRepository.class),
                    outbox,
                    mock(PasswordEncoder.class),
                    mock(JwtKeyService.class),
                    new ObjectMapper(),
                    TransactionOperations.withoutTransaction(),
                    mock(RestClient.class),
                    mock(RestClient.class),
                    "test-token",
                    604800);

    private void account(UUID id, String role) {
        Credential c = new Credential(id, "user@example.test", "hash", role, true, true, "An");
        when(credentials.byId(id)).thenReturn(Optional.of(c));
    }

    @Test
    void anAttendeeBecomesAVendorIsSignedOutEverywhereAndUserServiceIsTold() {
        UUID id = UUID.randomUUID();
        account(id, "ATTENDEE");
        when(credentials.promoteAttendee(id, "VENDOR")).thenReturn(1);

        assertThat(service.grantRole(id, " vendor ")).isEqualTo("VENDOR");

        verify(credentials).promoteAttendee(id, "VENDOR");
        verify(sessions).revokeUser(id);
        verify(outbox).append(any(), eq("UserRoleChanged"), eq(id),
                argThat(json -> json.contains("\"role\":\"VENDOR\"") && json.contains(id.toString())));
    }

    @Test
    void onlyOrganizerAndVendorCanBeGranted() {
        UUID id = UUID.randomUUID();
        account(id, "ATTENDEE");

        assertThatThrownBy(() -> service.grantRole(id, "ADMIN"))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
        verify(credentials, never()).promoteAttendee(any(), anyString());
        verifyNoInteractions(sessions, outbox);
    }

    /** An organizer owns events and payouts; turning it into anything else would orphan them. */
    @Test
    void anAccountThatIsNoLongerAnAttendeeIsAConflictAndNothingChanges() {
        UUID id = UUID.randomUUID();
        account(id, "ORGANIZER");

        assertThatThrownBy(() -> service.grantRole(id, "VENDOR"))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
        verify(credentials, never()).promoteAttendee(any(), anyString());
        verifyNoInteractions(sessions, outbox);
    }

    /** Two admins clicking at once: the guarded UPDATE touches no row for the second one. */
    @Test
    void aLostRaceIsAConflictAndPublishesNothing() {
        UUID id = UUID.randomUUID();
        account(id, "ATTENDEE");
        when(credentials.promoteAttendee(id, "ORGANIZER")).thenReturn(0);

        assertThatThrownBy(() -> service.grantRole(id, "ORGANIZER"))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
        verifyNoInteractions(sessions, outbox);
    }

    @Test
    void anUnknownUserIsA404() {
        UUID id = UUID.randomUUID();
        when(credentials.byId(id)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.grantRole(id, "VENDOR"))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
    }

    @Test
    void theEndpointGrantsTheRoleForAnAdmin() throws Exception {
        UUID id = UUID.randomUUID();
        when(auth.grantRole(id, "VENDOR")).thenReturn("VENDOR");

        mvc.perform(patch("/api/v1/admin/users/{id}/role", id)
                        .with(jwt().authorities(new SimpleGrantedAuthority("ROLE_ADMIN")))
                        .contentType("application/json")
                        .content("{\"role\":\"VENDOR\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("VENDOR"));
        verify(auth).grantRole(id, "VENDOR");
    }

    @Test
    void anyoneButAnAdminIsRefused() throws Exception {
        mvc.perform(patch("/api/v1/admin/users/{id}/role", UUID.randomUUID())
                        .with(jwt().authorities(new SimpleGrantedAuthority("ROLE_ORGANIZER")))
                        .contentType("application/json")
                        .content("{\"role\":\"VENDOR\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(patch("/api/v1/admin/users/{id}/role", UUID.randomUUID())
                        .contentType("application/json")
                        .content("{\"role\":\"VENDOR\"}"))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(auth);
    }

    @Test
    void organizerAndVendorCanBeRevoked() {
        for (String role : new String[] {"ORGANIZER", "VENDOR"}) {
            UUID id = UUID.randomUUID();
            account(id, role);
            when(credentials.demoteToAttendee(id)).thenReturn(1);

            assertThat(service.revokeRole(id)).isEqualTo("ATTENDEE");

            verify(credentials).demoteToAttendee(id);
            verify(sessions).revokeUser(id);
            verify(outbox).append(any(), eq("UserRoleChanged"), eq(id),
                    argThat(json -> json.contains("\"role\":\"ATTENDEE\"")
                            && json.contains("\"fullName\":\"An\"") && json.contains(id.toString())));
        }
    }

    @Test
    void revokeRejectsOtherRolesAndLostRaces() {
        for (String role : new String[] {"ATTENDEE", "ADMIN", "ORGANIZER"}) {
            UUID id = UUID.randomUUID();
            account(id, role);
            when(credentials.demoteToAttendee(id)).thenReturn(0);
            assertThatThrownBy(() -> service.revokeRole(id))
                    .isInstanceOfSatisfying(ResponseStatusException.class, e -> {
                        assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
                        assertThat(e.getReason()).isEqualTo("Chỉ tài khoản ORGANIZER hoặc VENDOR mới có thể từ bỏ vai trò");
                    });
        }
        verifyNoInteractions(sessions, outbox);
    }

    @Test
    void revokeUnknownUserIsNotFound() {
        UUID id = UUID.randomUUID();
        when(credentials.byId(id)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.revokeRole(id))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> {
                    assertThat(e.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
                    assertThat(e.getReason()).isEqualTo("Không tìm thấy người dùng");
                });
        verify(credentials, never()).demoteToAttendee(any());
        verifyNoInteractions(sessions, outbox);
    }

    @Test
    void adminCanRevokeRole() throws Exception {
        UUID id = UUID.randomUUID();
        when(auth.revokeRole(id)).thenReturn("ATTENDEE");
        mvc.perform(post("/api/v1/admin/users/{id}/role/revoke", id)
                        .with(jwt().authorities(new SimpleGrantedAuthority("ROLE_ADMIN"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.userId").value(id.toString()))
                .andExpect(jsonPath("$.role").value("ATTENDEE"));
        verify(auth).revokeRole(id);
    }

    @Test
    void nonAdminCannotRevokeRole() throws Exception {
        mvc.perform(post("/api/v1/admin/users/{id}/role/revoke", UUID.randomUUID())
                        .with(jwt().authorities(new SimpleGrantedAuthority("ROLE_ORGANIZER"))))
                .andExpect(status().isForbidden());
        verifyNoInteractions(auth);
    }
}
