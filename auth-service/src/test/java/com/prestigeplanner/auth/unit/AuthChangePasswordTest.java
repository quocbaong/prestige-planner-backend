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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.auth.config.SecurityConfig;
import com.prestigeplanner.auth.controller.PasswordController;
import com.prestigeplanner.auth.dto.request.ChangePasswordRequest;
import com.prestigeplanner.auth.entity.Credential;
import com.prestigeplanner.auth.repository.AuthOutboxRepository;
import com.prestigeplanner.auth.repository.CredentialRepository;
import com.prestigeplanner.auth.repository.LoginAuditRepository;
import com.prestigeplanner.auth.repository.RefreshSessionRepository;
import com.prestigeplanner.auth.service.AuthApplicationService;
import com.prestigeplanner.auth.service.JwtKeyService;
import com.prestigeplanner.auth.service.PasswordRecoveryService;
import com.prestigeplanner.auth.web.RefreshCookieFactory;

import jakarta.servlet.http.Cookie;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;

/**
 * Changing the password from a signed-in session. Before this endpoint existed the profile modal
 * validated the two new-password boxes and then reported success without calling anything.
 */
@WebMvcTest(PasswordController.class)
@Import(SecurityConfig.class)
class AuthChangePasswordTest {
    private static final String BODY =
            "{\"currentPassword\":\"old-secret\",\"newPassword\":\"new-secret\"}";

    @Autowired MockMvc mvc;
    @MockBean PasswordRecoveryService passwords;
    @MockBean JwtDecoder jwtDecoder;

    private final CredentialRepository credentials = mock(CredentialRepository.class);
    private final RefreshSessionRepository sessions = mock(RefreshSessionRepository.class);
    private final PasswordEncoder encoder = mock(PasswordEncoder.class);
    private final AuthApplicationService service =
            new AuthApplicationService(
                    credentials,
                    sessions,
                    mock(LoginAuditRepository.class),
                    mock(AuthOutboxRepository.class),
                    encoder,
                    mock(JwtKeyService.class),
                    new ObjectMapper(),
                    TransactionOperations.withoutTransaction(),
                    mock(RestClient.class),
                    mock(RestClient.class),
                    "test-token",
                    604800);

    private void account(UUID id, boolean active) {
        Credential c = new Credential(id, "user@example.test", "old-hash", "ATTENDEE", true, active, "An");
        when(credentials.byId(id)).thenReturn(Optional.of(c));
    }

    private static String sha256(String raw) throws Exception {
        return Base64.getEncoder()
                .encodeToString(
                        MessageDigest.getInstance("SHA-256")
                                .digest(raw.getBytes(StandardCharsets.UTF_8)));
    }

    private static ChangePasswordRequest request(String current, String next) {
        return new ChangePasswordRequest(current, next);
    }

    @Test
    void storesTheNewHashAndEndsEveryOtherSessionButTheOneMakingTheChange() throws Exception {
        UUID id = UUID.randomUUID();
        account(id, true);
        when(encoder.matches("old-secret", "old-hash")).thenReturn(true);
        when(encoder.encode("new-secret")).thenReturn("new-hash");

        service.changePassword(id, request("old-secret", "new-secret"), "this-device");

        verify(credentials).password(id, "new-hash");
        verify(sessions).revokeUserExcept(id, sha256("this-device"), "this-device");
        verify(sessions, never()).revokeUser(any());
    }

    @Test
    void withoutTheCallersRefreshTokenEverySessionIsEnded() {
        UUID id = UUID.randomUUID();
        account(id, true);
        when(encoder.matches("old-secret", "old-hash")).thenReturn(true);
        when(encoder.encode("new-secret")).thenReturn("new-hash");

        service.changePassword(id, request("old-secret", "new-secret"), null);

        verify(credentials).password(id, "new-hash");
        verify(sessions).revokeUser(id);
    }

    /**
     * 400 and not 401: the web client treats any 401 as an expired access token, refreshes and
     * replays the request, so a wrong current password would loop instead of showing its message.
     */
    @Test
    void aWrongCurrentPasswordIsA400AndChangesNothing() {
        UUID id = UUID.randomUUID();
        account(id, true);
        when(encoder.matches("wrong", "old-hash")).thenReturn(false);

        assertThatThrownBy(() -> service.changePassword(id, request("wrong", "new-secret"), "t"))
                .isInstanceOfSatisfying(
                        ResponseStatusException.class,
                        e -> {
                            assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
                            assertThat(e.getReason()).isEqualTo("Mật khẩu hiện tại không đúng");
                        });
        verify(credentials, never()).password(any(), anyString());
        verifyNoInteractions(sessions);
    }

    @Test
    void aDisabledAccountCannotChangeItsPassword() {
        UUID id = UUID.randomUUID();
        account(id, false);

        assertThatThrownBy(() -> service.changePassword(id, request("old-secret", "new-secret"), "t"))
                .isInstanceOfSatisfying(
                        ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));
        verify(credentials, never()).password(any(), anyString());
    }

    @Test
    void theEndpointRequiresASignedInUser() throws Exception {
        mvc.perform(post("/api/v1/auth/change-password").contentType("application/json").content(BODY))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(passwords);
    }

    @Test
    void theEndpointChangesThePasswordOfTheUserInTheTokenAndKeepsTheirCookieSession() throws Exception {
        UUID id = UUID.randomUUID();
        mvc.perform(
                        post("/api/v1/auth/change-password")
                                .with(jwt().jwt(t -> t.claim("userId", id.toString()).claim("typ", "access")))
                                .cookie(new Cookie(RefreshCookieFactory.NAME, "this-device"))
                                .contentType("application/json")
                                .content(BODY))
                .andExpect(status().isOk());

        verify(passwords)
                .change(
                        eq(id),
                        argThat(r -> "old-secret".equals(r.getCurrentPassword())
                                && "new-secret".equals(r.getNewPassword())),
                        eq("this-device"));
    }

    @Test
    void aServiceTokenCannotChangeAUsersPassword() throws Exception {
        mvc.perform(
                        post("/api/v1/auth/change-password")
                                .with(jwt().jwt(t -> t.claim("userId", UUID.randomUUID().toString())
                                        .claim("typ", "service")))
                                .contentType("application/json")
                                .content(BODY))
                .andExpect(status().isForbidden());
        verifyNoInteractions(passwords);
    }

    @Test
    void aShortNewPasswordIsRejectedBeforeReachingTheService() throws Exception {
        mvc.perform(
                        post("/api/v1/auth/change-password")
                                .with(jwt().jwt(t -> t.claim("userId", UUID.randomUUID().toString())
                                        .claim("typ", "access")))
                                .contentType("application/json")
                                .content("{\"currentPassword\":\"old-secret\",\"newPassword\":\"123\"}"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(passwords);
    }
}
