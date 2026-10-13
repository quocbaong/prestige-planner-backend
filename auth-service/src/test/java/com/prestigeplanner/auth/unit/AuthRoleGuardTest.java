package com.prestigeplanner.auth.unit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.auth.dto.request.*;
import com.prestigeplanner.auth.entity.Credential;
import com.prestigeplanner.auth.entity.RefreshSession;
import com.prestigeplanner.auth.repository.AuthOutboxRepository;
import com.prestigeplanner.auth.repository.CredentialRepository;
import com.prestigeplanner.auth.repository.LoginAuditRepository;
import com.prestigeplanner.auth.repository.RefreshSessionRepository;
import com.prestigeplanner.auth.service.AuthApplicationService;
import com.prestigeplanner.auth.service.JwtKeyService;

import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

import java.util.Optional;
import java.util.UUID;

/**
 * Guards the two privilege/verification defects from docs/Bug/bug-review-2026-09-26.md:
 * C1 (public registration could claim ADMIN) and C2 (unverified accounts could log in).
 */
class AuthRoleGuardTest {

    private static AuthApplicationService newService(
            CredentialRepository credentials,
            RefreshSessionRepository sessions,
            LoginAuditRepository audits,
            PasswordEncoder passwords) {
        return newService(credentials, sessions, audits, passwords, mock(AuthOutboxRepository.class));
    }

    private static AuthApplicationService newService(
            CredentialRepository credentials,
            RefreshSessionRepository sessions,
            LoginAuditRepository audits,
            PasswordEncoder passwords,
            AuthOutboxRepository outbox) {
        return new AuthApplicationService(
                credentials,
                sessions,
                audits,
                outbox,
                passwords,
                mock(JwtKeyService.class),
                new ObjectMapper(),
                // No real transaction manager in a unit test; the OTP paths are the only callers, and
                // AuthTokenPathTest is where their boundary is actually asserted.
                mock(TransactionOperations.class),
                mock(RestClient.class),
                mock(RestClient.class),
                "test-token",
                604800);
    }

    // ---- C1: ADMIN must not be self-assignable ----

    @Test
    void allowedRolesDoesNotContainAdmin() {
        assertFalse(AuthApplicationService.ALLOWED_ROLES.contains("ADMIN"));
        assertTrue(AuthApplicationService.ALLOWED_ROLES.contains("ATTENDEE"));
        assertTrue(AuthApplicationService.ALLOWED_ROLES.contains("ORGANIZER"));
    }

    @Test
    void registerRejectsAdminRole() {
        CredentialRepository credentials = mock(CredentialRepository.class);
        AuthApplicationService service =
                newService(credentials, mock(RefreshSessionRepository.class),
                        mock(LoginAuditRepository.class), mock(PasswordEncoder.class));

        for (String attempt : new String[] {"ADMIN", "admin", "AdMiN"}) {
            ResponseStatusException ex =
                    assertThrows(
                            ResponseStatusException.class,
                            () ->
                                    service.register(
                                            new RegisterRequest(
                                                    "Kẻ mạo danh",
                                                    "attacker@example.test",
                                                    "password123",
                                                    attempt,
                                                    null)),
                            "role=" + attempt + " must not be registrable");
            assertEquals(400, ex.getStatusCode().value(), "role=" + attempt);
        }

        verify(credentials, never()).insert(any());
    }

    @Test
    void registerStillAcceptsOrganizer() {
        CredentialRepository credentials = mock(CredentialRepository.class);
        PasswordEncoder passwords = mock(PasswordEncoder.class);
        when(credentials.existsEmail("org@example.test")).thenReturn(false);
        when(passwords.encode("password123")).thenReturn("bcrypt-hash");
        AuthApplicationService service =
                newService(credentials, mock(RefreshSessionRepository.class),
                        mock(LoginAuditRepository.class), passwords);

        assertDoesNotThrow(
                () ->
                        service.register(
                                new RegisterRequest(
                                        "Ban tổ chức", "org@example.test", "password123", "ORGANIZER", "Công ty")));

        verify(credentials)
                .insert(argThat(c -> c.getRole().equals("ORGANIZER") && !c.isVerified()));
    }

    // ---- C2: unverified accounts must not obtain tokens ----

    private static Credential credential(boolean verified, boolean active) {
        return new Credential(
                UUID.randomUUID(), "user@example.test", "bcrypt-hash", "ATTENDEE", verified, active,
                "Người dùng thử");
    }

    @Test
    void loginRejectsUnverifiedAccount() {
        CredentialRepository credentials = mock(CredentialRepository.class);
        PasswordEncoder passwords = mock(PasswordEncoder.class);
        LoginAuditRepository audits = mock(LoginAuditRepository.class);
        Credential unverified = credential(false, true);
        when(credentials.byEmail("user@example.test")).thenReturn(Optional.of(unverified));
        when(passwords.matches("password123", "bcrypt-hash")).thenReturn(true);
        AuthApplicationService service =
                newService(credentials, mock(RefreshSessionRepository.class), audits, passwords);

        ResponseStatusException ex =
                assertThrows(
                        ResponseStatusException.class,
                        () -> service.login(new LoginRequest("user@example.test", "password123", false)));

        assertEquals(403, ex.getStatusCode().value(), "correct password but unverified must not yield tokens");
        verify(audits).record("user@example.test", unverified.getUserId(), false);
    }

    @Test
    void loginStillRejectsWrongPasswordWith401() {
        CredentialRepository credentials = mock(CredentialRepository.class);
        PasswordEncoder passwords = mock(PasswordEncoder.class);
        when(credentials.byEmail("user@example.test")).thenReturn(Optional.of(credential(true, true)));
        when(passwords.matches("wrong-password", "bcrypt-hash")).thenReturn(false);
        AuthApplicationService service =
                newService(credentials, mock(RefreshSessionRepository.class),
                        mock(LoginAuditRepository.class), passwords);

        ResponseStatusException ex =
                assertThrows(
                        ResponseStatusException.class,
                        () -> service.login(new LoginRequest("user@example.test", "wrong-password", false)));

        assertEquals(401, ex.getStatusCode().value());
    }

    @Test
    void loginStillRejectsInactiveAccountWith401() {
        CredentialRepository credentials = mock(CredentialRepository.class);
        PasswordEncoder passwords = mock(PasswordEncoder.class);
        when(credentials.byEmail("user@example.test")).thenReturn(Optional.of(credential(true, false)));
        when(passwords.matches("password123", "bcrypt-hash")).thenReturn(true);
        AuthApplicationService service =
                newService(credentials, mock(RefreshSessionRepository.class),
                        mock(LoginAuditRepository.class), passwords);

        ResponseStatusException ex =
                assertThrows(
                        ResponseStatusException.class,
                        () -> service.login(new LoginRequest("user@example.test", "password123", false)));

        assertEquals(401, ex.getStatusCode().value());
    }

    @Test
    void refreshRejectsUnverifiedAccount() {
        CredentialRepository credentials = mock(CredentialRepository.class);
        RefreshSessionRepository sessions = mock(RefreshSessionRepository.class);
        Credential unverified = credential(false, true);
        when(sessions.validSession(anyString(), anyString()))
                .thenReturn(
                        Optional.of(
                                RefreshSession.builder()
                                        .userId(unverified.getUserId())
                                        .remembered(true)
                                        .build()));
        when(credentials.byId(unverified.getUserId())).thenReturn(Optional.of(unverified));
        AuthApplicationService service =
                newService(credentials, sessions, mock(LoginAuditRepository.class), mock(PasswordEncoder.class));

        ResponseStatusException ex =
                assertThrows(ResponseStatusException.class, () -> service.refresh("raw-refresh-token"));

        assertEquals(401, ex.getStatusCode().value());
        verify(sessions, never()).revokeToken(anyString(), anyString());
    }

    // ---- bootstrap provisioning must announce itself so user-service can build the profile ----

    @Test
    void provisionAdminCreatesVerifiedAdminAndAnnouncesIt() {
        CredentialRepository credentials = mock(CredentialRepository.class);
        PasswordEncoder passwords = mock(PasswordEncoder.class);
        AuthOutboxRepository outbox = mock(AuthOutboxRepository.class);
        when(credentials.existsEmail("admin@example.test")).thenReturn(false);
        when(passwords.encode("S3cret-bootstrap")).thenReturn("bcrypt-bootstrap");
        AuthApplicationService service =
                newService(
                        credentials,
                        mock(RefreshSessionRepository.class),
                        mock(LoginAuditRepository.class),
                        passwords,
                        outbox);

        assertTrue(service.provisionAdmin("admin@example.test", "S3cret-bootstrap"));

        verify(credentials)
                .insert(
                        argThat(
                                c ->
                                        c.getEmail().equals("admin@example.test")
                                                && c.getRole().equals("ADMIN")
                                                && c.isVerified()
                                                && c.isActive()
                                                && c.getPasswordHash().equals("bcrypt-bootstrap")));
        // Without this event user-service never creates the profile row, and every subsequent
        // login fails with 503 "User profile is not synchronized yet".
        verify(outbox)
                .append(
                        any(UUID.class),
                        eq("UserRegistered"),
                        any(UUID.class),
                        argThat(
                                payload ->
                                        payload.contains("admin@example.test")
                                                && payload.contains("ADMIN")
                                                && payload.contains("\"isVerified\":true")));
    }

    @Test
    void provisionAdminIsNoOpWhenAccountAlreadyExists() {
        CredentialRepository credentials = mock(CredentialRepository.class);
        AuthOutboxRepository outbox = mock(AuthOutboxRepository.class);
        when(credentials.existsEmail("admin@example.test")).thenReturn(true);
        AuthApplicationService service =
                newService(
                        credentials,
                        mock(RefreshSessionRepository.class),
                        mock(LoginAuditRepository.class),
                        mock(PasswordEncoder.class),
                        outbox);

        assertFalse(service.provisionAdmin("admin@example.test", "S3cret-bootstrap"));

        verify(credentials, never()).insert(any());
        verify(outbox, never()).append(any(), anyString(), any(), anyString());
    }

    // ---- H7: the OTP endpoints must not reveal whether an address is registered ----

    @Test
    void resendOtpForUnknownEmailIsIndistinguishableFromSuccess() {
        CredentialRepository credentials = mock(CredentialRepository.class);
        AuthOutboxRepository outbox = mock(AuthOutboxRepository.class);
        when(credentials.byEmail("nobody@example.test")).thenReturn(Optional.empty());
        AuthApplicationService service =
                newService(
                        credentials,
                        mock(RefreshSessionRepository.class),
                        mock(LoginAuditRepository.class),
                        mock(PasswordEncoder.class),
                        outbox);

        // A 404 here would hand an enumerating caller its answer for free.
        assertDoesNotThrow(() -> service.resendOtp("nobody@example.test"));

        verify(outbox, never()).append(any(), anyString(), any(), anyString());
    }

    @Test
    void resendOtpForAlreadyVerifiedAccountIsIndistinguishableFromSuccess() {
        CredentialRepository credentials = mock(CredentialRepository.class);
        AuthOutboxRepository outbox = mock(AuthOutboxRepository.class);
        when(credentials.byEmail("user@example.test")).thenReturn(Optional.of(credential(true, true)));
        AuthApplicationService service =
                newService(
                        credentials,
                        mock(RefreshSessionRepository.class),
                        mock(LoginAuditRepository.class),
                        mock(PasswordEncoder.class),
                        outbox);

        // Was a 409 "Account already verified"; that answer told a caller the address exists.
        assertDoesNotThrow(() -> service.resendOtp("user@example.test"));

        verify(outbox, never()).append(any(), anyString(), any(), anyString());
    }

    @Test
    void forgotPasswordForUnknownEmailIsIndistinguishableFromSuccess() {
        CredentialRepository credentials = mock(CredentialRepository.class);
        AuthOutboxRepository outbox = mock(AuthOutboxRepository.class);
        when(credentials.byEmail("nobody@example.test")).thenReturn(Optional.empty());
        AuthApplicationService service =
                newService(
                        credentials,
                        mock(RefreshSessionRepository.class),
                        mock(LoginAuditRepository.class),
                        mock(PasswordEncoder.class),
                        outbox);

        assertDoesNotThrow(() -> service.forgotPassword("nobody@example.test"));

        verify(outbox, never()).append(any(), anyString(), any(), anyString());
    }

    @Test
    void registerForAnExistingEmailIsIndistinguishableFromAFreshRegistration() {
        CredentialRepository credentials = mock(CredentialRepository.class);
        AuthOutboxRepository outbox = mock(AuthOutboxRepository.class);
        when(credentials.existsEmail("user@example.test")).thenReturn(true);
        AuthApplicationService service =
                newService(
                        credentials,
                        mock(RefreshSessionRepository.class),
                        mock(LoginAuditRepository.class),
                        mock(PasswordEncoder.class),
                        outbox);

        // Was a 409 "Email already exists"; that answer told a caller the address is registered.
        assertDoesNotThrow(
                () ->
                        service.register(
                                new RegisterRequest(
                                        "Trùng địa chỉ",
                                        "user@example.test",
                                        "password123",
                                        "ATTENDEE",
                                        null)));

        verify(credentials, never()).insert(any());
        verify(outbox, never()).append(any(), anyString(), any(), anyString());
    }
}
