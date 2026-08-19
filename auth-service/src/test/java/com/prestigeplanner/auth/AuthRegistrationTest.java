package com.prestigeplanner.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AuthRegistrationTest {
    @Test
    void registrationWritesCredentialAndUserRegisteredOutbox() {
        AuthRepository repository = mock(AuthRepository.class);
        PasswordEncoder passwords = mock(PasswordEncoder.class);
        JwtKeyService jwt = mock(JwtKeyService.class);
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        @SuppressWarnings("unchecked") ValueOperations<String, String> values = mock(ValueOperations.class);
        JavaMailSender mail = mock(JavaMailSender.class);
        when(redis.opsForValue()).thenReturn(values);
        when(passwords.encode("password123")).thenReturn("bcrypt-hash");

        AuthApplicationService service = new AuthApplicationService(repository, passwords, jwt, redis, mail,
                new ObjectMapper(), "http://127.0.0.1:1", 604800, "no-reply@localhost");
        service.register(new RegisterRequest("Nguyễn An", "new@example.test", "password123", "ATTENDEE", null));

        verify(repository).insert(argThat(c -> c.email().equals("new@example.test")
                && c.role().equals("ATTENDEE") && c.passwordHash().equals("bcrypt-hash")));
        verify(repository).outbox(any(UUID.class), eq("UserRegistered"), any(UUID.class),
                argThat(payload -> payload.contains("new@example.test") && payload.contains("Nguyễn An")));
        verify(values).set(startsWith("otp:new@example.test"), matches("\\d{6}"), any());
        verify(mail).send(any(org.springframework.mail.SimpleMailMessage.class));
    }
}