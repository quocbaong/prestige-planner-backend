package com.prestigeplanner.auth.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.auth.dto.request.*;
import com.prestigeplanner.auth.dto.response.*;
import com.prestigeplanner.auth.entity.Credential;
import com.prestigeplanner.auth.repository.AuthOutboxRepository;
import com.prestigeplanner.auth.repository.CredentialRepository;
import com.prestigeplanner.auth.repository.LoginAuditRepository;
import com.prestigeplanner.auth.repository.RefreshSessionRepository;
import com.prestigeplanner.auth.service.AuthApplicationService;
import com.prestigeplanner.auth.service.JwtKeyService;
import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.UUID;

class AuthServiceContextTest {
    @Test
    void refreshRotatesSessionAndLogoutRevokesAllSessions() throws Exception {
        CredentialRepository credentials = mock(CredentialRepository.class);
        RefreshSessionRepository sessions = mock(RefreshSessionRepository.class);
        LoginAuditRepository audits = mock(LoginAuditRepository.class);
        AuthOutboxRepository outbox = mock(AuthOutboxRepository.class);
        PasswordEncoder passwords = mock(PasswordEncoder.class);
        JwtKeyService jwt = mock(JwtKeyService.class);
        UUID userId = UUID.randomUUID();
        Credential c = new Credential(userId, "admin@example.com", "hash", "ADMIN", true, true);
        when(sessions.validUser(anyString(), eq("old-refresh"))).thenReturn(Optional.of(userId));
        when(credentials.byId(userId)).thenReturn(Optional.of(c));
        when(jwt.accessToken(c, "Admin")).thenReturn("rsa-access");

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(
                "/internal/users/" + userId,
                exchange -> {
                    byte[] body =
                            ("{\"id\":\""
                                            + userId
                                            + "\",\"email\":\"admin@example.com\",\"fullName\":\"Admin\",\"role\":\"ADMIN\",\"isVerified\":true}")
                                    .getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, body.length);
                    exchange.getResponseBody().write(body);
                    exchange.close();
                });
        server.start();
        try {
            var service =
                    new AuthApplicationService(
                            credentials,
                            sessions,
                            audits,
                            outbox,
                            passwords,
                            jwt,
                            mock(StringRedisTemplate.class),
                            mock(JavaMailSender.class),
                            new ObjectMapper(),
                            "http://127.0.0.1:" + server.getAddress().getPort(),
                            604800,
                            "no-reply@localhost");
            AuthResponse response = service.refresh("old-refresh");
            service.logout(userId);
            assertThat(response.getAccessToken()).isEqualTo("rsa-access");
            assertThat(response.getUser().getFullName()).isEqualTo("Admin");
            verify(sessions).revokeToken(anyString(), eq("old-refresh"));
            verify(sessions).create(any(), eq(userId), anyString(), any());
            verify(sessions).revokeUser(userId);
        } finally {
            server.stop(0);
        }
    }
}
