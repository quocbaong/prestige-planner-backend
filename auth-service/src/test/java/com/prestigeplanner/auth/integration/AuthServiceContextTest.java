package com.prestigeplanner.auth.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.auth.dto.response.*;
import com.prestigeplanner.auth.entity.Credential;
import com.prestigeplanner.auth.entity.RefreshSession;
import com.prestigeplanner.auth.repository.AuthOutboxRepository;
import com.prestigeplanner.auth.repository.CredentialRepository;
import com.prestigeplanner.auth.repository.LoginAuditRepository;
import com.prestigeplanner.auth.repository.RefreshSessionRepository;
import com.prestigeplanner.auth.service.AuthApplicationService;
import com.prestigeplanner.auth.service.JwtKeyService;
import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.web.client.RestClient;

import java.net.InetSocketAddress;
import java.util.Optional;
import java.util.UUID;

/**
 * Builds the service against *real* HTTP clients pointed at a port nothing listens on, which is as
 * close as a unit test gets to "user-service is down".
 *
 * <p>Before H8 this test could not exist: {@code refresh()} read the profile over the wire, so an
 * unreachable user-service made it fail. The assertion is now the opposite one -- with the network
 * gone, refresh and logout still have to answer.
 */
class AuthServiceContextTest {

    /** A port that was just bound and released, so connecting to it is refused immediately. */
    private static String deadUserService() throws Exception {
        HttpServer probe = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        int port = probe.getAddress().getPort();
        probe.stop(0);
        return "http://127.0.0.1:" + port;
    }

    @Test
    void refreshRotatesSessionAndLogoutRevokesAllSessionsWithUserServiceUnreachable()
            throws Exception {
        CredentialRepository credentials = mock(CredentialRepository.class);
        RefreshSessionRepository sessions = mock(RefreshSessionRepository.class);
        LoginAuditRepository audits = mock(LoginAuditRepository.class);
        AuthOutboxRepository outbox = mock(AuthOutboxRepository.class);
        PasswordEncoder passwords = mock(PasswordEncoder.class);
        JwtKeyService jwt = mock(JwtKeyService.class);
        UUID userId = UUID.randomUUID();
        Credential c =
                new Credential(userId, "admin@example.com", "hash", "ADMIN", true, true, "Admin");
        when(sessions.validSession(anyString(), eq("old-refresh")))
                .thenReturn(
                        Optional.of(
                                RefreshSession.builder()
                                        .userId(userId)
                                        .remembered(true)
                                        .build()));
        when(credentials.byId(userId)).thenReturn(Optional.of(c));
        when(jwt.accessToken(c, "Admin")).thenReturn("rsa-access");

        String unreachable = deadUserService();
        AuthApplicationService service =
                new AuthApplicationService(
                        credentials,
                        sessions,
                        audits,
                        outbox,
                        passwords,
                        jwt,
                        new ObjectMapper(),
                        mock(TransactionOperations.class),
                        RestClient.builder().baseUrl(unreachable).build(),
                        RestClient.builder().baseUrl(unreachable).build(),
                        "test-token",
                        604800);

        AuthResponse response = service.refresh("old-refresh").tokens();
        service.logout(userId, null);

        assertThat(response.getAccessToken()).isEqualTo("rsa-access");
        // The name comes from the credential now, so there is no profile to build -- and nothing to
        // fetch it from.
        assertThat(response.getUser()).isNull();
        verify(sessions).revokeToken(anyString(), eq("old-refresh"));
        verify(sessions).create(any(), eq(userId), anyString(), any(), anyBoolean());
        verify(sessions).revokeUser(userId);
    }
}
