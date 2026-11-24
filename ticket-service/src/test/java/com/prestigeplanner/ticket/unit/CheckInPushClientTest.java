package com.prestigeplanner.ticket.unit;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.ticket.client.CheckInPushClient;
import com.prestigeplanner.ticket.dto.request.CheckInRequest;
import com.prestigeplanner.ticket.dto.response.CheckInResultResponse;
import com.prestigeplanner.ticket.entity.Ticket;
import com.prestigeplanner.ticket.repository.TicketRepository;
import com.prestigeplanner.ticket.service.TicketApplicationService;
import com.prestigeplanner.ticket.service.impl.TicketCheckInServiceImpl;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.*;
import org.springframework.mock.env.MockEnvironment;

class CheckInPushClientTest {
    private final UUID ticket = UUID.randomUUID(), event = UUID.randomUUID(), owner = UUID.randomUUID(), organizer = UUID.randomUUID();
    private final Instant checked = Instant.parse("2026-11-24T12:00:00Z");
    private final CheckInResultResponse result = new CheckInResultResponse(ticket, event, "code", "name", "type", "USED", checked);
    private final TicketApplicationService application = mock(TicketApplicationService.class);
    private final TicketRepository repository = mock(TicketRepository.class);
    private final ObjectMapper json = new ObjectMapper();
    private final List<String> paths = new CopyOnWriteArrayList<>();
    private final List<JsonNode> bodies = new CopyOnWriteArrayList<>();
    private final List<JsonNode> authBodies = new CopyOnWriteArrayList<>();
    private final CountDownLatch received = new CountDownLatch(2);
    private HttpServer server;
    private CheckInPushClient client;
    private volatile int chatStatus = 200;
    private volatile boolean slow;

    @BeforeEach void setup() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v1/internal/service-tokens", exchange -> {
            authBodies.add(json.readTree(exchange.getRequestBody()));
            byte[] body = "{\"access_token\":\"test-token\",\"token_type\":\"Bearer\",\"expires_in\":300}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length); exchange.getResponseBody().write(body); exchange.close();
        });
        server.createContext("/internal/v1/realtime/users/", exchange -> {
            paths.add(exchange.getRequestURI().getPath());
            bodies.add(json.readTree(exchange.getRequestBody()));
            assertThat(exchange.getRequestHeaders().getFirst("Authorization")).isEqualTo("Bearer test-token");
            received.countDown();
            if (slow) try { Thread.sleep(2500); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            try { exchange.sendResponseHeaders(chatStatus, -1); } catch (Exception ignored) {} finally { exchange.close(); }
        });
        server.setExecutor(java.util.concurrent.Executors.newCachedThreadPool(r -> { Thread t = new Thread(r); t.setDaemon(true); return t; }));
        server.start();
        when(repository.findById(ticket)).thenReturn(Optional.of(Ticket.builder().ownerId(owner).build()));
        when(application.checkin(any(), eq(organizer))).thenReturn(result);
    }
    @AfterEach void close() { if (client != null) client.close(); server.stop(0); }
    private TicketCheckInServiceImpl service(String secret) {
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        client = new CheckInPushClient(repository, json, new MockEnvironment()
                .withProperty("prestigeplanner.ticket.auth-internal-url", base)
                .withProperty("prestigeplanner.ticket.chat-service-url", base)
                .withProperty("prestigeplanner.ticket.service-client-secret", secret));
        var service = new TicketCheckInServiceImpl(application); service.setPush(client); return service;
    }
    @Test void publishesBothEventsAndCachesToken() throws Exception {
        assertThat(service("secret").checkIn(new CheckInRequest(), organizer)).isSameAs(result);
        assertThat(received.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(paths).containsExactly("/internal/v1/realtime/users/" + owner + "/events", "/internal/v1/realtime/users/" + organizer + "/events");
        assertThat(bodies.get(0).path("event").asText()).isEqualTo("ticket:checked-in");
        assertThat(bodies.get(1).path("event").asText()).isEqualTo("event:attendee-checked-in");
        for (JsonNode body : bodies) {
            assertThat(body.path("payload").path("ticketId").asText()).isEqualTo(ticket.toString());
            assertThat(body.path("payload").path("eventId").asText()).isEqualTo(event.toString());
            assertThat(body.path("payload").path("checkedInAt").asText()).isEqualTo(checked.toString());
        }
        assertThat(authBodies).hasSize(1);
        assertThat(authBodies.get(0).path("client_id").asText()).isEqualTo("ticket-service");
        assertThat(authBodies.get(0).path("scope").asText()).isEqualTo("chat:realtime:publish");
        assertThat(authBodies.get(0).path("audience").asText()).isEqualTo("chat-service");
        assertThat(authBodies.get(0).path("grant_type").asText()).isEqualTo("client_credentials");
        assertThat(authBodies.get(0).path("client_secret").asText()).isEqualTo("secret");
    }
    @Test void waitsForOuterCommit() throws Exception {
        var service = service("secret");
        org.springframework.transaction.support.TransactionSynchronizationManager.initSynchronization();
        org.springframework.transaction.support.TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            assertThat(service.checkIn(new CheckInRequest(), organizer)).isSameAs(result);
            assertThat(received.await(200, TimeUnit.MILLISECONDS)).isFalse();
            for (var synchronization : org.springframework.transaction.support.TransactionSynchronizationManager.getSynchronizations()) synchronization.afterCommit();
            assertThat(received.await(5, TimeUnit.SECONDS)).isTrue();
        } finally {
            org.springframework.transaction.support.TransactionSynchronizationManager.clearSynchronization();
            org.springframework.transaction.support.TransactionSynchronizationManager.setActualTransactionActive(false);
        }
    }
    @Test void missingOwnerOnlyNotifiesOrganizer() throws Exception {
        when(repository.findById(ticket)).thenReturn(Optional.of(Ticket.builder().build()));
        assertThat(service("secret").checkIn(new CheckInRequest(), organizer)).isSameAs(result);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (paths.isEmpty() && System.nanoTime() < deadline) Thread.sleep(10);
        assertThat(paths).containsExactly("/internal/v1/realtime/users/" + organizer + "/events");
    }
    @Test void chatErrorDoesNotChangeResult() throws Exception {
        chatStatus = 500; assertThat(service("secret").checkIn(new CheckInRequest(), organizer)).isSameAs(result);
        assertThat(received.await(5, TimeUnit.SECONDS)).isTrue();
    }
    @Test void timeoutDoesNotChangeResult() throws Exception {
        slow = true; long before = System.nanoTime();
        assertThat(service("secret").checkIn(new CheckInRequest(), organizer)).isSameAs(result);
        assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - before)).isLessThan(1500);
        assertThat(received.await(5, TimeUnit.SECONDS)).isTrue();
    }
    @Test void blankSecretDoesNotChangeResultOrCallServers() throws Exception {
        assertThat(service("").checkIn(new CheckInRequest(), organizer)).isSameAs(result);
        client.close(); assertThat(received.await(300, TimeUnit.MILLISECONDS)).isFalse();
        assertThat(authBodies).isEmpty(); assertThat(paths).isEmpty();
    }
    @Test void failureDoesNotPublish() throws Exception {
        var service = service("secret"); when(application.checkin(any(), eq(organizer))).thenThrow(new IllegalStateException());
        assertThatThrownBy(() -> service.checkIn(new CheckInRequest(), organizer)).isInstanceOf(IllegalStateException.class);
        assertThat(received.await(300, TimeUnit.MILLISECONDS)).isFalse(); assertThat(authBodies).isEmpty();
    }
}
