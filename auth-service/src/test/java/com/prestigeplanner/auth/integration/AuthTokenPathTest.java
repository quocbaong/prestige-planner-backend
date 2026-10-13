package com.prestigeplanner.auth.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.auth.dto.request.LoginRequest;
import com.prestigeplanner.auth.dto.request.ResetPasswordRequest;
import com.prestigeplanner.auth.dto.request.VerifyOtpRequest;
import com.prestigeplanner.auth.dto.response.AuthResponse;
import com.prestigeplanner.auth.dto.response.UserResponse;
import com.prestigeplanner.auth.entity.Credential;
import com.prestigeplanner.auth.entity.RefreshSession;
import com.prestigeplanner.auth.repository.AuthOutboxRepository;
import com.prestigeplanner.auth.repository.CredentialRepository;
import com.prestigeplanner.auth.repository.LoginAuditRepository;
import com.prestigeplanner.auth.repository.RefreshSessionRepository;
import com.prestigeplanner.auth.service.AuthApplicationService;
import com.prestigeplanner.auth.service.JwtKeyService;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.Test;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The token path as H8 left it, asserted where the defect is observable.
 *
 * <p>Three properties, each of which the old code broke: {@code refresh()} signs a token without
 * touching user-service, {@code login()} still calls it but never with a transaction open, and the
 * OTP endpoints finish their remote check before opening one.
 */
class AuthTokenPathTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    // ---- the transaction boundary, made visible ----

    /**
     * Stands in for the {@code TransactionTemplate} Spring Boot auto-configures. It records whether a
     * transaction is open at any instant, so a test can catch a remote call or a bcrypt hash
     * happening inside one. {@code executeWithoutResult} is a default method that funnels here, so
     * implementing {@code execute} covers both call styles.
     */
    static final class TransactionProbe implements TransactionOperations {
        final AtomicBoolean open = new AtomicBoolean();
        final AtomicInteger entered = new AtomicInteger();

        @Override
        public <T> T execute(TransactionCallback<T> action) {
            entered.incrementAndGet();
            open.set(true);
            try {
                return action.doInTransaction(null);
            } finally {
                open.set(false);
            }
        }
    }

    /** Everything the service touches, so a test only states the part it cares about. */
    private static final class Fixture {
        final CredentialRepository credentials = mock(CredentialRepository.class);
        final RefreshSessionRepository sessions = mock(RefreshSessionRepository.class);
        final LoginAuditRepository audits = mock(LoginAuditRepository.class);
        final AuthOutboxRepository outbox = mock(AuthOutboxRepository.class);
        final PasswordEncoder passwords = mock(PasswordEncoder.class);
        final JwtKeyService jwt = mock(JwtKeyService.class);
        final TransactionProbe transactions = new TransactionProbe();

        AuthApplicationService service(RestClient users, RestClient notifications) {
            return new AuthApplicationService(
                    credentials,
                    sessions,
                    audits,
                    outbox,
                    passwords,
                    jwt,
                    new ObjectMapper(),
                    transactions,
                    users,
                    notifications,
                    "test-token",
                    604800);
        }
    }

    // ---- a stand-in user-service / notification-service ----

    private static HttpServer server(HttpHandler handler) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", handler);
        server.start();
        return server;
    }

    private static RestClient client(HttpServer server) {
        return RestClient.builder()
                .baseUrl("http://127.0.0.1:" + server.getAddress().getPort())
                .build();
    }

    /** Its own timeouts, so a test can prove a slow peer is abandoned rather than waited on. */
    private static RestClient client(HttpServer server, long timeoutMs) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofMillis(timeoutMs));
        factory.setReadTimeout(Duration.ofMillis(timeoutMs));
        return RestClient.builder()
                .baseUrl("http://127.0.0.1:" + server.getAddress().getPort())
                .requestFactory(factory)
                .build();
    }

    /** Always sends a body, even on an error status: a bodyless response confuses HttpURLConnection. */
    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    /** Serialised through the real DTO, so a rename cannot silently break the stub's shape. */
    private static String profile(UUID id, String fullName, boolean isVerified) {
        try {
            return JSON.writeValueAsString(
                    UserResponse.builder()
                            .id(id)
                            .email("user@example.test")
                            .fullName(fullName)
                            .role("ATTENDEE")
                            .isVerified(isVerified)
                            .build());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static Credential attendee(UUID id, String cachedName) {
        return new Credential(
                id, "user@example.test", "bcrypt-hash", "ATTENDEE", true, true, cachedName);
    }

    /** A verified account whose password matches, so login gets as far as reading the profile. */
    private static Fixture loginFixture() {
        Fixture f = new Fixture();
        when(f.credentials.byEmail("user@example.test"))
                .thenReturn(Optional.of(attendee(UUID.randomUUID(), "Nguyễn An")));
        when(f.passwords.matches("password123", "bcrypt-hash")).thenReturn(true);
        return f;
    }

    // ---- refresh: the hot path must not touch the network ----

    @Test
    void refreshSignsTheCachedNameWithoutTouchingUserService() {
        Fixture f = new Fixture();
        UUID userId = UUID.randomUUID();
        Credential c = attendee(userId, "Nguyễn An");
        when(f.sessions.validSession(anyString(), eq("old-refresh")))
                .thenReturn(
                        Optional.of(
                                RefreshSession.builder()
                                        .userId(userId)
                                        .remembered(true)
                                        .build()));
        when(f.credentials.byId(userId)).thenReturn(Optional.of(c));
        when(f.jwt.accessToken(c, "Nguyễn An")).thenReturn("rsa-access");
        // Deliberately a bare mock: any interaction at all fails the verification below.
        RestClient users = mock(RestClient.class);

        AuthResponse response = f.service(users, mock(RestClient.class)).refresh("old-refresh").tokens();

        assertThat(response.getAccessToken()).isEqualTo("rsa-access");
        // The browser throws this field away, which is why not building it costs nothing and buys a
        // network-free refresh.
        assertThat(response.getUser()).isNull();
        verifyNoInteractions(users);
        verify(f.sessions).revokeToken(anyString(), eq("old-refresh"));
        verify(f.sessions).create(any(), eq(userId), anyString(), any(), anyBoolean());
    }

    @Test
    void refreshStillAnswersForAnAccountWithNoCachedNameYet() {
        Fixture f = new Fixture();
        UUID userId = UUID.randomUUID();
        Credential c = attendee(userId, null);
        when(f.sessions.validSession(anyString(), anyString()))
                .thenReturn(
                        Optional.of(
                                RefreshSession.builder()
                                        .userId(userId)
                                        .remembered(false)
                                        .build()));
        when(f.credentials.byId(userId)).thenReturn(Optional.of(c));
        when(f.jwt.accessToken(c, null)).thenReturn("rsa-access");

        AuthResponse response =
                f.service(mock(RestClient.class), mock(RestClient.class)).refresh("old-refresh").tokens();

        // Accounts created before V6 have a null here. JwtKeyService already omits a blank claim, so
        // this has to issue a usable token rather than fail; the name arrives at the next login.
        assertThat(response.getAccessToken()).isEqualTo("rsa-access");
    }

    // ---- the OTP endpoints: remote check first, one transaction around the writes ----

    @Test
    void verifyOtpWritesInsideOneTransactionAfterTheRemoteCheck() throws Exception {
        Fixture f = new Fixture();
        UUID userId = UUID.randomUUID();
        when(f.credentials.byEmail("user@example.test"))
                .thenReturn(Optional.of(attendee(userId, "Nguyễn An")));
        AtomicBoolean sawOpenTransaction = new AtomicBoolean();
        AtomicBoolean wroteInsideTransaction = new AtomicBoolean();
        AtomicInteger calls = new AtomicInteger();
        doAnswer(
                        invocation -> {
                            wroteInsideTransaction.set(f.transactions.open.get());
                            return null;
                        })
                .when(f.credentials)
                .verified("user@example.test");
        HttpServer notifications =
                server(
                        exchange -> {
                            calls.incrementAndGet();
                            if (f.transactions.open.get()) sawOpenTransaction.set(true);
                            respond(exchange, 200, "{}");
                        });
        try {
            f.service(mock(RestClient.class), client(notifications))
                    .verifyOtp(new VerifyOtpRequest("user@example.test", "123456"));

            assertThat(calls).hasValue(1);
            // The remote check must finish before the transaction opens, not run inside it -- that is
            // the whole of the OTP half of H8.
            assertThat(sawOpenTransaction).isFalse();
            assertThat(f.transactions.entered).hasValue(1);
            // ...and the two writes must be inside it, or the outbox pattern loses its atomicity.
            assertThat(wroteInsideTransaction).isTrue();
            verify(f.outbox).append(any(), eq("UserVerificationChanged"), eq(userId), anyString());
        } finally {
            notifications.stop(0);
        }
    }

    @Test
    void verifyOtpWritesNothingWhenTheCodeIsRejected() throws Exception {
        Fixture f = new Fixture();
        HttpServer notifications =
                server(exchange -> respond(exchange, 400, "{\"error\":\"bad code\"}"));
        try {
            AuthApplicationService service = f.service(mock(RestClient.class), client(notifications));

            ResponseStatusException ex =
                    catchThrowableOfType(
                            () ->
                                    service.verifyOtp(
                                            new VerifyOtpRequest("user@example.test", "000000")),
                            ResponseStatusException.class);

            assertThat(ex.getStatusCode().value()).isEqualTo(400);
            // Not merely "did not write": no transaction was opened at all, which is what proves the
            // remote call sits outside the boundary rather than inside one that rolled back.
            assertThat(f.transactions.entered).hasValue(0);
            verify(f.credentials, never()).verified(anyString());
            verify(f.outbox, never()).append(any(), anyString(), any(), anyString());
        } finally {
            notifications.stop(0);
        }
    }

    @Test
    void resetPasswordHashesOutsideTheTransactionAndWritesInsideIt() throws Exception {
        Fixture f = new Fixture();
        UUID userId = UUID.randomUUID();
        when(f.credentials.byEmail("user@example.test"))
                .thenReturn(Optional.of(attendee(userId, "Nguyễn An")));
        AtomicBoolean hashedInsideTransaction = new AtomicBoolean();
        AtomicBoolean wroteInsideTransaction = new AtomicBoolean();
        when(f.passwords.encode("new-password"))
                .thenAnswer(
                        invocation -> {
                            hashedInsideTransaction.set(f.transactions.open.get());
                            return "bcrypt-new";
                        });
        doAnswer(
                        invocation -> {
                            wroteInsideTransaction.set(f.transactions.open.get());
                            return null;
                        })
                .when(f.credentials)
                .password(userId, "bcrypt-new");
        HttpServer notifications = server(exchange -> respond(exchange, 200, "{}"));
        try {
            f.service(mock(RestClient.class), client(notifications))
                    .resetPassword(
                            new ResetPasswordRequest(
                                    "user@example.test", "123456", "new-password"));

            // bcrypt is the slowest thing in this method; holding a pooled connection across it is
            // exactly the waste H8 is about.
            assertThat(hashedInsideTransaction).isFalse();
            assertThat(wroteInsideTransaction).isTrue();
            verify(f.sessions).revokeUser(userId);
        } finally {
            notifications.stop(0);
        }
    }

    @Test
    void resetPasswordWritesNothingWhenTheCodeIsRejected() throws Exception {
        Fixture f = new Fixture();
        HttpServer notifications =
                server(exchange -> respond(exchange, 400, "{\"error\":\"bad code\"}"));
        try {
            AuthApplicationService service = f.service(mock(RestClient.class), client(notifications));

            ResponseStatusException ex =
                    catchThrowableOfType(
                            () ->
                                    service.resetPassword(
                                            new ResetPasswordRequest(
                                                    "user@example.test", "000000", "new-password")),
                            ResponseStatusException.class);

            assertThat(ex.getStatusCode().value()).isEqualTo(400);
            assertThat(f.transactions.entered).hasValue(0);
            verify(f.credentials, never()).password(any(), anyString());
            verify(f.sessions, never()).revokeUser(any());
        } finally {
            notifications.stop(0);
        }
    }

    // ---- login: the one remaining caller, and how it waits ----

    @Test
    void loginWaitsOutTheProfileRaceAndSucceeds() throws Exception {
        Fixture f = new Fixture();
        UUID userId = UUID.randomUUID();
        Credential c = attendee(userId, null);
        when(f.credentials.byEmail("user@example.test")).thenReturn(Optional.of(c));
        when(f.passwords.matches("password123", "bcrypt-hash")).thenReturn(true);
        when(f.jwt.accessToken(c, "Nguyễn An")).thenReturn("rsa-access");
        AtomicInteger calls = new AtomicInteger();
        HttpServer users =
                server(
                        exchange ->
                                // user-service builds its row from the UserRegistered event, so the
                                // first lookups after a registration really do 404.
                                respond(
                                        exchange,
                                        calls.incrementAndGet() < 3 ? 404 : 200,
                                        profile(userId, "Nguyễn An", true)));
        try {
            AuthResponse response =
                    f.service(client(users), mock(RestClient.class))
                            .login(new LoginRequest("user@example.test", "password123", false));

            assertThat(calls).hasValue(3);
            assertThat(response.getAccessToken()).isEqualTo("rsa-access");
            assertThat(response.getUser().getFullName()).isEqualTo("Nguyễn An");
        } finally {
            users.stop(0);
        }
    }

    @Test
    void loginFailsFastWhenUserServiceIsBroken() throws Exception {
        Fixture f = loginFixture();
        AtomicInteger calls = new AtomicInteger();
        HttpServer users =
                server(
                        exchange -> {
                            calls.incrementAndGet();
                            respond(exchange, 500, "{\"error\":\"boom\"}");
                        });
        try {
            AuthApplicationService service = f.service(client(users), mock(RestClient.class));

            ResponseStatusException ex =
                    catchThrowableOfType(
                            () ->
                                    service.login(
                                            new LoginRequest("user@example.test", "password123", false)),
                            ResponseStatusException.class);

            assertThat(ex.getStatusCode().value()).isEqualTo(503);
            assertThat(ex.getReason()).isEqualTo("User profile is not synchronized yet");
            // A 5xx is an incident, not the registration race: retrying only makes the caller wait.
            assertThat(calls).hasValue(1);
        } finally {
            users.stop(0);
        }
    }

    @Test
    void loginFailsFastOnAReadTimeout() throws Exception {
        Fixture f = loginFixture();
        AtomicInteger calls = new AtomicInteger();
        HttpServer users =
                server(
                        exchange -> {
                            calls.incrementAndGet();
                            sleep(1000);
                            respond(exchange, 200, "{}");
                        });
        try {
            AuthApplicationService service = f.service(client(users, 200), mock(RestClient.class));

            ResponseStatusException ex =
                    catchThrowableOfType(
                            () ->
                                    service.login(
                                            new LoginRequest("user@example.test", "password123", false)),
                            ResponseStatusException.class);

            assertThat(ex.getStatusCode().value()).isEqualTo(503);
            // A socket timeout means the path is dead, so spending the budget on it cannot help.
            // This is also what bounds the old unbounded wait: with no read timeout, attempt one
            // would never have returned at all.
            assertThat(calls).hasValue(1);
        } finally {
            users.stop(0);
        }
    }

    @Test
    void loginCachesTheNameItReadAndSignsWithIt() throws Exception {
        Fixture f = new Fixture();
        UUID userId = UUID.randomUUID();
        Credential c = attendee(userId, null);
        when(f.credentials.byEmail("user@example.test")).thenReturn(Optional.of(c));
        when(f.passwords.matches("password123", "bcrypt-hash")).thenReturn(true);
        when(f.jwt.accessToken(c, "Nguyễn An")).thenReturn("rsa-access");
        HttpServer users =
                server(exchange -> respond(exchange, 200, profile(userId, "Nguyễn An", true)));
        try {
            AuthResponse response =
                    f.service(client(users), mock(RestClient.class))
                            .login(new LoginRequest("user@example.test", "password123", false));

            // The write-back. This is what lets every later refresh sign its token offline.
            verify(f.credentials).fullName(userId, "Nguyễn An");
            assertThat(response.getUser().getFullName()).isEqualTo("Nguyễn An");
        } finally {
            users.stop(0);
        }
    }

    @Test
    void loginKeepsTheCachedNameWhenTheProfileHasNone() throws Exception {
        Fixture f = new Fixture();
        UUID userId = UUID.randomUUID();
        Credential c = attendee(userId, "Tên Đã Cache");
        when(f.credentials.byEmail("user@example.test")).thenReturn(Optional.of(c));
        when(f.passwords.matches("password123", "bcrypt-hash")).thenReturn(true);
        when(f.jwt.accessToken(c, "Tên Đã Cache")).thenReturn("rsa-access");
        HttpServer users = server(exchange -> respond(exchange, 200, profile(userId, "   ", true)));
        try {
            f.service(client(users), mock(RestClient.class))
                    .login(new LoginRequest("user@example.test", "password123", false));

            // Writing a blank over a good cached name would strip the claim from every token minted
            // until the next login put it back.
            verify(f.credentials, never()).fullName(any(), any());
            verify(f.jwt).accessToken(c, "Tên Đã Cache");
        } finally {
            users.stop(0);
        }
    }

    @Test
    void loginReportsTheVerificationWeJustConfirmedEvenWhenUserServiceLags() throws Exception {
        Fixture f = new Fixture();
        UUID userId = UUID.randomUUID();
        Credential c = attendee(userId, "Nguyễn An");
        when(f.credentials.byEmail("user@example.test")).thenReturn(Optional.of(c));
        when(f.passwords.matches("password123", "bcrypt-hash")).thenReturn(true);
        when(f.jwt.accessToken(c, "Nguyễn An")).thenReturn("rsa-access");
        // user-service has not consumed UserVerificationChanged yet, so its copy still says false.
        HttpServer users =
                server(exchange -> respond(exchange, 200, profile(userId, "Nguyễn An", false)));
        try {
            AuthResponse response =
                    f.service(client(users), mock(RestClient.class))
                            .login(new LoginRequest("user@example.test", "password123", false));

            assertThat(response.getUser().getIsVerified()).isTrue();
        } finally {
            users.stop(0);
        }
    }
}
