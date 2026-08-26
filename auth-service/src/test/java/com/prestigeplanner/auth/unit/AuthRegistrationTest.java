package com.prestigeplanner.auth.unit;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.auth.dto.request.*;
import com.prestigeplanner.auth.dto.response.*;
import com.prestigeplanner.auth.repository.AuthOutboxRepository;
import com.prestigeplanner.auth.repository.CredentialRepository;
import com.prestigeplanner.auth.repository.LoginAuditRepository;
import com.prestigeplanner.auth.repository.RefreshSessionRepository;
import com.prestigeplanner.auth.service.AuthApplicationService;
import com.prestigeplanner.auth.service.JwtKeyService;

import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.UUID;

class AuthRegistrationTest {
    @Test
    void registrationWritesCredentialAndUserRegisteredOutbox() {
        CredentialRepository credentials = mock(CredentialRepository.class);
        RefreshSessionRepository sessions = mock(RefreshSessionRepository.class);
        LoginAuditRepository audits = mock(LoginAuditRepository.class);
        AuthOutboxRepository outbox = mock(AuthOutboxRepository.class);
        PasswordEncoder passwords = mock(PasswordEncoder.class);
        JwtKeyService jwt = mock(JwtKeyService.class);
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        @SuppressWarnings("unchecked")
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(passwords.encode("password123")).thenReturn("bcrypt-hash");

        AuthApplicationService service =
                new AuthApplicationService(
                        credentials,
                        sessions,
                        audits,
                        outbox,
                        passwords,
                        jwt,
                        redis,
                        new ObjectMapper(),
                        "http://127.0.0.1:1",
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
                                                && c.getPasswordHash().equals("bcrypt-hash")));
        verify(outbox)
                .append(
                        any(UUID.class),
                        eq("UserRegistered"),
                        any(UUID.class),
                        argThat(
                                payload ->
                                        payload.contains("new@example.test")
                                                && payload.contains("Nguyễn An")));
        verify(values).set(startsWith("otp:new@example.test"), matches("\\d{6}"), any());
        verify(outbox)
                .append(
                        any(UUID.class),
                        eq("auth.otp.requested"),
                        any(UUID.class),
                        argThat(payload -> payload.contains("new@example.test") && payload.contains("generation")));
    }
}
