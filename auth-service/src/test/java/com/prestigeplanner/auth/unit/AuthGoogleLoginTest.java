package com.prestigeplanner.auth.unit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.auth.dto.request.GoogleAuthRequest;
import com.prestigeplanner.auth.dto.response.AuthResponse;
import com.prestigeplanner.auth.dto.response.GoogleUserClaims;
import com.prestigeplanner.auth.entity.Credential;
import com.prestigeplanner.auth.repository.AuthOutboxRepository;
import com.prestigeplanner.auth.repository.CredentialRepository;
import com.prestigeplanner.auth.repository.LoginAuditRepository;
import com.prestigeplanner.auth.repository.RefreshSessionRepository;
import com.prestigeplanner.auth.service.AuthApplicationService;
import com.prestigeplanner.auth.service.GoogleTokenVerifier;
import com.prestigeplanner.auth.service.JwtKeyService;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

import java.util.Optional;
import java.util.UUID;

class AuthGoogleLoginTest {
    private CredentialRepository credentials;
    private RefreshSessionRepository sessions;
    private LoginAuditRepository audits;
    private AuthOutboxRepository outbox;
    private PasswordEncoder passwords;
    private JwtKeyService jwt;
    private GoogleTokenVerifier googleVerifier;
    private AuthApplicationService service;

    @BeforeEach
    void setUp() {
        credentials = mock(CredentialRepository.class);
        sessions = mock(RefreshSessionRepository.class);
        audits = mock(LoginAuditRepository.class);
        outbox = mock(AuthOutboxRepository.class);
        passwords = mock(PasswordEncoder.class);
        jwt = mock(JwtKeyService.class);
        googleVerifier = mock(GoogleTokenVerifier.class);

        when(passwords.encode(anyString())).thenReturn("hashed-random-pwd");
        when(jwt.accessToken(any(Credential.class), anyString())).thenReturn("mock-access-token");

        service = new AuthApplicationService(
                credentials,
                sessions,
                audits,
                outbox,
                passwords,
                jwt,
                new ObjectMapper(),
                mock(TransactionOperations.class),
                RestClient.builder().baseUrl("http://127.0.0.1:65535").build(),
                RestClient.builder().baseUrl("http://127.0.0.1:65535").build(),
                "test-token",
                googleVerifier,
                604800
        );
    }

    @Test
    void authenticateWithGoogle_NewUser_RegistersAndReturnsTokens() {
        String idToken = "valid-google-id-token";
        GoogleUserClaims claims = new GoogleUserClaims(
                "newuser@gmail.com",
                "New Google User",
                "https://picture.url",
                "sub-123456",
                true
        );
        when(googleVerifier.verify(idToken)).thenReturn(claims);
        when(credentials.byEmail("newuser@gmail.com")).thenReturn(Optional.empty());

        GoogleAuthRequest request = new GoogleAuthRequest(idToken, "ORGANIZER");
        AuthResponse response = service.authenticateWithGoogle(request);

        assertThat(response).isNotNull();
        assertThat(response.getAccessToken()).isEqualTo("mock-access-token");
        assertThat(response.getUser().getEmail()).isEqualTo("newuser@gmail.com");
        assertThat(response.getUser().getFullName()).isEqualTo("New Google User");
        assertThat(response.getUser().getRole()).isEqualTo("ATTENDEE");

        verify(credentials).insert(argThat(c ->
                c.getEmail().equals("newuser@gmail.com")
                && c.getRole().equals("ATTENDEE")
                && c.isVerified()
                && c.isActive()
        ));
        verify(outbox).append(any(UUID.class), eq("UserRegistered"), any(UUID.class),
                argThat(payload -> payload.contains("newuser@gmail.com")
                        && payload.contains("\"role\":\"ATTENDEE\"")));
        verify(audits).record(eq("newuser@gmail.com"), any(UUID.class), eq(true));
        verify(sessions).create(any(UUID.class), any(UUID.class), anyString(), any(), anyBoolean());
    }

    @Test
    void authenticateWithGoogle_ExistingUser_LogsInSuccessfully() {
        String idToken = "existing-user-token";
        GoogleUserClaims claims = new GoogleUserClaims(
                "existing@gmail.com",
                "Existing User",
                "https://picture.url",
                "sub-9999",
                true
        );
        UUID userId = UUID.randomUUID();
        Credential existing = new Credential(
                userId,
                "existing@gmail.com",
                "existing-hash",
                "ORGANIZER",
                true,
                true,
                "Existing User"
        );

        when(googleVerifier.verify(idToken)).thenReturn(claims);
        when(credentials.byEmail("existing@gmail.com")).thenReturn(Optional.of(existing));

        GoogleAuthRequest request = new GoogleAuthRequest(idToken, null);
        AuthResponse response = service.authenticateWithGoogle(request);

        assertThat(response).isNotNull();
        assertThat(response.getAccessToken()).isEqualTo("mock-access-token");
        assertThat(response.getUser().getEmail()).isEqualTo("existing@gmail.com");
        assertThat(response.getUser().getRole()).isEqualTo("ORGANIZER");

        verify(credentials, never()).insert(any());
        verify(audits).record("existing@gmail.com", userId, true);
        verify(sessions).create(any(UUID.class), eq(userId), anyString(), any(), anyBoolean());
    }

    @Test
    void authenticateWithGoogle_DisabledUser_ThrowsForbidden() {
        String idToken = "banned-token";
        GoogleUserClaims claims = new GoogleUserClaims(
                "banned@gmail.com",
                "Banned User",
                null,
                "sub-banned",
                true
        );
        UUID userId = UUID.randomUUID();
        Credential banned = new Credential(
                userId,
                "banned@gmail.com",
                "banned-hash",
                "ATTENDEE",
                true,
                false, // disabled
                "Banned User"
        );

        when(googleVerifier.verify(idToken)).thenReturn(claims);
        when(credentials.byEmail("banned@gmail.com")).thenReturn(Optional.of(banned));

        GoogleAuthRequest request = new GoogleAuthRequest(idToken, "ATTENDEE");

        assertThatThrownBy(() -> service.authenticateWithGoogle(request))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(e -> {
                    ResponseStatusException rse = (ResponseStatusException) e;
                    assertThat(rse.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
                });
    }

    @Test
    void authenticateWithGoogle_InvalidToken_ThrowsUnauthorized() {
        String invalidToken = "bad-token";
        when(googleVerifier.verify(invalidToken))
                .thenThrow(new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid token"));

        GoogleAuthRequest request = new GoogleAuthRequest(invalidToken, "ATTENDEE");

        assertThatThrownBy(() -> service.authenticateWithGoogle(request))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(e -> {
                    ResponseStatusException rse = (ResponseStatusException) e;
                    assertThat(rse.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
                });
    }
}
