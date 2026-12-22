package com.prestigeplanner.ticket.unit;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.ticket.dto.request.CheckInRequest;
import com.prestigeplanner.ticket.entity.Ticket;
import com.prestigeplanner.ticket.exception.TicketConflictException;
import com.prestigeplanner.ticket.exception.TicketWireException;
import com.prestigeplanner.ticket.qr.DynamicQrCodec;
import com.prestigeplanner.ticket.repository.TicketRepository;
import com.prestigeplanner.ticket.repository.TicketRowProjection;
import com.prestigeplanner.ticket.service.TicketApplicationService;
import com.prestigeplanner.ticket.service.TicketConfirmationService;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.springframework.http.HttpStatus;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.web.server.ResponseStatusException;

class TicketCheckInTest {
    private static final String SECRET = "test-only-secret-at-least-thirty-two-characters";
    private final UUID event = UUID.randomUUID(), organizer = UUID.randomUUID(), id = UUID.randomUUID();
    private final Instant start = Instant.parse("2026-11-24T12:00:00Z");
    private final TicketRepository store = mock(TicketRepository.class);
    private final AtomicInteger calls = new AtomicInteger();
    private HttpServer server;
    private String status = "PUBLISHED";
    private boolean online;
    private Instant eventStart = start;
    private Ticket ticket;

    @BeforeEach void setup() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", e -> {
            calls.incrementAndGet();
            String date = eventStart == null ? "null" : "\"" + eventStart + "\"";
            byte[] body = ("{\"organizerId\":\"" + organizer + "\",\"status\":\"" + status + "\",\"isOnline\":" + online + ",\"startDate\":" + date + "}").getBytes(StandardCharsets.UTF_8);
            e.getResponseHeaders().set("Content-Type", "application/json");
            e.sendResponseHeaders(200, body.length); e.getResponseBody().write(body); e.close();
        });
        server.start();
        ticket = Ticket.builder().id(id).eventId(event).status("ACTIVE").tokenVersion(1).holderName("Guest").build();
        when(store.findById(id)).thenAnswer(inv -> Optional.of(ticket));
        when(store.markUsed(id, event, organizer)).thenReturn(1);
        TicketRowProjection row = mock(TicketRowProjection.class);
        when(row.getId()).thenReturn(id); when(row.getEventId()).thenReturn(event);
        when(row.getHolderName()).thenReturn("Guest"); when(row.getTicketTypeName()).thenReturn("VIP");
        when(row.getStatus()).thenReturn("USED"); when(row.getCheckedInAt()).thenReturn(start);
        when(store.findRowById(id)).thenReturn(Optional.of(row));
    }
    @AfterEach void tearDown() { server.stop(0); }
    private DynamicQrCodec codec(Instant now) { return new DynamicQrCodec(SECRET, 60, 10, Clock.fixed(now, ZoneOffset.UTC)); }
    private TicketApplicationService service(Instant now) {
        return new TicketApplicationService(store, new MockEnvironment().withProperty("prestigeplanner.ticket.event-service-url", "http://127.0.0.1:" + server.getAddress().getPort()), mock(TicketConfirmationService.class), codec(now), Clock.fixed(now, ZoneOffset.UTC));
    }
    private CheckInRequest request(Instant now) { return new CheckInRequest(event, codec(now).issue(id, 1).payload()); }
    private void conflict(Instant now, String code) {
        assertThatThrownBy(() -> service(now).checkin(request(now), organizer)).isInstanceOfSatisfying(TicketConflictException.class, ex -> assertThat(ex.getCode()).isEqualTo(code));
    }
    private void invalid(Instant now, String token, String code) {
        assertThatThrownBy(() -> service(now).checkin(new CheckInRequest(event, token), organizer)).isInstanceOfSatisfying(TicketWireException.class, ex -> assertThat(ex.getCode()).isEqualTo(code));
    }
    @Test void successfulCheckInPublishesAfterReturn() throws Exception {
        UUID owner = UUID.randomUUID(); ticket.setOwnerId(owner);
        var received = new java.util.concurrent.CountDownLatch(2);
        var paths = new java.util.concurrent.CopyOnWriteArrayList<String>();
        server.createContext("/api/v1/internal/service-tokens", exchange -> {
            byte[] body = "{\"access_token\":\"stub\",\"token_type\":\"Bearer\",\"expires_in\":300}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length); exchange.getResponseBody().write(body); exchange.close();
        });
        server.createContext("/internal/v1/realtime/users/", exchange -> {
            paths.add(exchange.getRequestURI().getPath()); exchange.getRequestBody().readAllBytes();
            exchange.sendResponseHeaders(200, -1); exchange.close(); received.countDown();
        });
        String url = "http://127.0.0.1:" + server.getAddress().getPort();
        var push = new com.prestigeplanner.ticket.client.CheckInPushClient(store, new ObjectMapper(), new MockEnvironment()
                .withProperty("prestigeplanner.ticket.auth-internal-url", url)
                .withProperty("prestigeplanner.ticket.chat-service-url", url)
                .withProperty("prestigeplanner.ticket.service-client-secret", "stub-secret"));
        try {
            var checkin = new com.prestigeplanner.ticket.service.impl.TicketCheckInServiceImpl(service(start));
            checkin.setPush(push);
            assertThat(checkin.checkIn(request(start), organizer).status()).isEqualTo("USED");
            assertThat(received.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            assertThat(paths).containsExactly("/internal/v1/realtime/users/" + owner + "/events", "/internal/v1/realtime/users/" + organizer + "/events");
        } finally { push.close(); }
    }
    @Test void validationPrecedesOwnership() {
        assertThatThrownBy(() -> service(start).checkin(new CheckInRequest(null, "x"), organizer)).isInstanceOfSatisfying(TicketWireException.class, ex -> assertThat(ex.getCode()).isEqualTo("TICKET_INVALID_REQUEST"));
        assertThat(calls).hasValue(0);
    }
    @Test void configuredPolicyIsReturned() {
        var env = new MockEnvironment().withProperty("prestigeplanner.ticket.checkin.opens-before", "PT2H")
                .withProperty("prestigeplanner.ticket.checkin.closes-after-start", "PT45M");
        var application = new TicketApplicationService(store, env, mock(TicketConfirmationService.class), codec(start), Clock.fixed(start, ZoneOffset.UTC));
        assertThat(application.checkInPolicy()).containsEntry("opensBeforeMinutes", 120L).containsEntry("closesAfterStartMinutes", 45L);
    }
    @Test void eventGuardsPrecedeWindow() {
        status = "CANCELLED"; conflict(start.minusSeconds(20000), "EVENT_CANCELLED");
        status = "PUBLISHED"; online = true; conflict(start, "EVENT_ONLINE");
        online = false; eventStart = null; conflict(start, "CHECKIN_NOT_OPEN");
    }
    @Test void windowBoundariesAndBounds() {
        Instant open = start.minus(Duration.ofHours(3)), close = start.plus(Duration.ofMinutes(30));
        assertThat(service(open).checkin(request(open), organizer).status()).isEqualTo("USED");
        assertThat(service(close).checkin(request(close), organizer).status()).isEqualTo("USED");
        for (Instant now : List.of(open.minusSeconds(1), close.plusSeconds(1))) {
            assertThatThrownBy(() -> service(now).checkin(request(now), organizer)).isInstanceOfSatisfying(TicketConflictException.class, ex -> {
                assertThat(ex.getCode()).isEqualTo(now.isBefore(open) ? "CHECKIN_NOT_OPEN" : "CHECKIN_CLOSED");
                assertThat(ex.getFields()).containsEntry("opensAt", open).containsEntry("closesAt", close);
            });
        }
    }
    @Test void qrAndTicketStateErrors() throws Exception {
        invalid(start, codec(start.minusSeconds(120)).issue(id, 1).payload(), "QR_EXPIRED");
        invalid(start, new DynamicQrCodec("another-test-secret-at-least-thirty-two-characters", 60, 10, Clock.fixed(start, ZoneOffset.UTC)).issue(id, 1).payload(), "QR_INVALID");
        invalid(start, codec(start).issue(id, 2).payload(), "QR_INVALID");
        for (String value : List.of("QR-static", "TOTP_invalid_STEP_1", "TKT-code")) invalid(start, value, "QR_INVALID");
        ticket.setStatus("USED"); ticket.setCheckedInAt(start);
        assertThatThrownBy(() -> service(start).checkin(request(start), organizer)).isInstanceOfSatisfying(TicketConflictException.class, ex -> {
            assertThat(ex.getCode()).isEqualTo("TICKET_ALREADY_CHECKED_IN"); assertThat(ex.getFields()).containsEntry("checkedInAt", start);
        });
        for (String state : List.of("PENDING", "CANCELLED", "REFUNDED")) { ticket.setStatus(state); invalid(start, request(start).getToken(), "TICKET_NOT_VALID"); }
        ticket.setStatus("ACTIVE");
        String json = new ObjectMapper().findAndRegisterModules().writeValueAsString(service(start).checkin(request(start), organizer));
        assertThat(json).contains("holderName", "ticketTypeName").doesNotContain("holderEmail", "holderPhone", "qrCodeToken");
    }
    @Test void checkInCachesOwnershipButRechecksOrganizerAndExpiresAtTenSeconds() {
        Clock clock = mock(Clock.class);
        when(clock.instant()).thenReturn(start);
        var env = new MockEnvironment().withProperty("prestigeplanner.ticket.event-service-url", "http://127.0.0.1:" + server.getAddress().getPort());
        var application = new TicketApplicationService(store, env, mock(TicketConfirmationService.class), codec(start), clock);
        application.checkin(request(start), organizer);
        when(clock.instant()).thenReturn(start.plusSeconds(9));
        application.checkin(request(start), organizer);
        assertThat(calls).hasValue(1);
        assertThatThrownBy(() -> application.checkin(request(start), UUID.randomUUID()))
                .isInstanceOfSatisfying(ResponseStatusException.class, ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));
        assertThat(calls).hasValue(1);
        status = "CANCELLED";
        when(clock.instant()).thenReturn(start.plusSeconds(10));
        assertThatThrownBy(() -> application.checkin(request(start), organizer))
                .isInstanceOfSatisfying(TicketConflictException.class, ex -> assertThat(ex.getCode()).isEqualTo("EVENT_CANCELLED"));
        assertThat(calls).hasValue(2);
    }
    @Test void checkInTimesOutOnSlowOwnershipRead() {
        server.createContext("/api/v1/internal/events/", exchange -> {
            try { Thread.sleep(500); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        var env = new MockEnvironment()
                .withProperty("prestigeplanner.ticket.event-service-url", "http://127.0.0.1:" + server.getAddress().getPort())
                .withProperty("prestigeplanner.ticket.event-read-timeout-ms", "150");
        var application = new TicketApplicationService(store, env, mock(TicketConfirmationService.class), codec(start));
        assertThatThrownBy(() -> application.checkin(request(start), organizer))
                .isInstanceOfSatisfying(ResponseStatusException.class, ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY))
                .hasRootCauseInstanceOf(java.net.SocketTimeoutException.class);
    }
}
