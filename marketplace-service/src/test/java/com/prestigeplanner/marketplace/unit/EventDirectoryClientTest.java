package com.prestigeplanner.marketplace.unit;

import com.prestigeplanner.marketplace.client.EventDirectoryClient;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class EventDirectoryClientTest {
    private HttpServer server;
    private EventDirectoryClient client;
    private int status = 200;
    private String body = "";
    private final AtomicReference<String> path = new AtomicReference<>();
    private final AtomicReference<String> token = new AtomicReference<>();

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            path.set(exchange.getRequestURI().getPath());
            token.set(exchange.getRequestHeaders().getFirst("X-Service-Token"));
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        client = new EventDirectoryClient("http://127.0.0.1:" + server.getAddress().getPort(), "event-token");
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void callsOwnershipWithTokenAndReadsRealEvent() {
        body = """
                {"eventId":"event", "organizerId":"organizer", "title":"Title", "status":"PUBLISHED",
                 "venue":"Venue", "address":"Address", "city":"City", "timezone":"Asia/Bangkok",
                 "startDate":"2026-12-01T09:00:00Z", "endDate":"2026-12-01T12:00:00Z"}
                """;
        var event = client.getEvent("event");
        assertEquals("/api/v1/internal/events/event/ownership", path.get());
        assertEquals("event-token", token.get());
        assertEquals("organizer", event.organizerId());
        assertEquals("Venue", event.venue());
        assertEquals("Address", event.address());
        assertEquals("City", event.city());
        assertEquals(Instant.parse("2026-12-01T09:00:00Z"), event.startDate());
        assertEquals(Instant.parse("2026-12-01T12:00:00Z"), event.endDate());
    }

    @Test
    void notFoundIsBadRequest() {
        status = 404;
        assertStatus(HttpStatus.BAD_REQUEST);
    }

    @Test
    void upstreamFailureIsUnavailable() {
        status = 500;
        assertStatus(HttpStatus.SERVICE_UNAVAILABLE);
    }

    @Test
    void invalidResponseIsUnavailable() {
        body = "{\"eventId\":\"event\"}";
        assertStatus(HttpStatus.SERVICE_UNAVAILABLE);
        body = "not json";
        assertStatus(HttpStatus.SERVICE_UNAVAILABLE);
    }

    @Test
    void connectionFailureIsUnavailable() {
        server.stop(0);
        assertStatus(HttpStatus.SERVICE_UNAVAILABLE);
    }

    private void assertStatus(HttpStatus expected) {
        assertEquals(expected, assertThrows(ResponseStatusException.class, () -> client.getEvent("event")).getStatusCode());
    }
}
