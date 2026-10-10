package com.prestigeplanner.auth.unit;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.auth.dto.request.*;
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

import java.util.UUID;

class AuthRegistrationTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    /**
     * True when the payload is the auth.otp.requested event and carries no code. The code is minted
     * by notification-service now, so auth must neither mail it nor, worse, store it.
     */
    private static boolean otpRequestWithoutCode(String payload) {
        try {
            var body = JSON.readTree(payload).get("payload");
            return body != null && "registration".equals(body.path("otpType").asText()) && !body.has("otp");
        } catch (Exception e) {
            return false;
        }
    }

    @Test
    void registrationWritesCredentialAndUserRegisteredOutbox() {
        CredentialRepository credentials = mock(CredentialRepository.class);
        RefreshSessionRepository sessions = mock(RefreshSessionRepository.class);
        LoginAuditRepository audits = mock(LoginAuditRepository.class);
        AuthOutboxRepository outbox = mock(AuthOutboxRepository.class);
        PasswordEncoder passwords = mock(PasswordEncoder.class);
        JwtKeyService jwt = mock(JwtKeyService.class);
        when(passwords.encode("password123")).thenReturn("bcrypt-hash");

        AuthApplicationService service =
                new AuthApplicationService(
                        credentials,
                        sessions,
                        audits,
                        outbox,
                        passwords,
                        jwt,
                        new ObjectMapper(),
                        // register() never opens a transaction; AuthTokenPathTest owns that boundary.
                        mock(TransactionOperations.class),
                        mock(RestClient.class),
                        mock(RestClient.class),
                        "test-token",
                        604800);
        service.register(
                new RegisterRequest(
                        "Nguyễn An", "new@example.test", "password123", "ATTENDEE", null));

        verify(credentials)
                .insert(
                        argThat(
                                c ->
                                        c.getEmail().equals("new@example.test")
                                                && c.getRole().equals("ATTENDEE")
                                                && c.getPasswordHash().equals("bcrypt-hash")
                                                // Cached here so that refresh() can sign the token
                                                // without asking user-service for the name.
                                                && "Nguyễn An".equals(c.getFullName())));
        verify(outbox)
                .append(
                        any(UUID.class),
                        eq("UserRegistered"),
                        any(UUID.class),
                        argThat(
                                payload ->
                                        payload.contains("new@example.test")
                                                && payload.contains("Nguyễn An")));
        // The old assertion here checked redis.opsForValue().set("otp:..."). Both the Redis write
        // and the code in the payload are gone; what matters now is that the request still goes out.
        verify(outbox)
                .append(
                        any(UUID.class),
                        eq("auth.otp.requested"),
                        any(UUID.class),
                        argThat(
                                payload ->
                                        payload.contains("new@example.test")
                                                && otpRequestWithoutCode(payload)));
    }
}
