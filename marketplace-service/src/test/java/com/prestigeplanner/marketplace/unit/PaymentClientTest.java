package com.prestigeplanner.marketplace.unit;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.marketplace.client.PaymentClient;
import com.prestigeplanner.marketplace.entity.ServiceBooking;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class PaymentClientTest {
    private HttpServer server;
    private PaymentClient client;
    private final ObjectMapper json = new ObjectMapper();
    private int status = 200;
    private String response = "{\"paymentId\":\"provider-ref\",\"paymentUrl\":\"https://pay.payos.vn/checkout\",\"status\":\"PENDING\",\"amount\":300000}";
    private final AtomicReference<JsonNode> body = new AtomicReference<>();
    private final AtomicReference<String> path = new AtomicReference<>();
    private final AtomicReference<String> token = new AtomicReference<>();
    private final AtomicReference<String> method = new AtomicReference<>();

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            method.set(exchange.getRequestMethod());
            path.set(exchange.getRequestURI().getPath());
            token.set(exchange.getRequestHeaders().getFirst("X-Service-Token"));
            body.set(json.readTree(exchange.getRequestBody()));
            byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        client = new PaymentClient(json, "http://127.0.0.1:" + server.getAddress().getPort(), "payment-token");
    }

    @AfterEach
    void stop() { server.stop(0); }

    private PaymentClient.Authorization authorize(String kind) {
        var booking = ServiceBooking.builder().id("SB-1").organizerId("organizer").vendorId("vendor").eventId("event").build();
        return client.authorize(booking, "deterministic-id", 300000L, kind);
    }

    @Test
    void sendsExactBookingAuthorizationContractOverHttp() {
        for (String kind : new String[]{"DEPOSIT", "SHORTFALL"}) {
            var result = authorize(kind);
            assertEquals("https://pay.payos.vn/checkout", result.paymentUrl());
            assertEquals("PENDING", result.status());
            assertEquals("POST", method.get());
            assertEquals("/api/v1/internal/payments/authorize", path.get());
            assertEquals("payment-token", token.get());
            JsonNode request = body.get();
            assertEquals(12, request.size());
            assertEquals("deterministic-id", request.path("registrationId").asText());
            assertEquals("organizer", request.path("userId").asText());
            assertEquals("organizer", request.path("organizerId").asText());
            assertEquals("event", request.path("eventId").asText());
            assertEquals("vendor", request.path("vendorId").asText());
            assertEquals("SB-1", request.path("bookingId").asText());
            assertEquals(300000L, request.path("amount").asLong());
            assertEquals("PAYOS", request.path("provider").asText());
            assertEquals("SERVICE_BOOKING", request.path("purpose").asText());
            assertEquals("VENDOR", request.path("payeeType").asText());
            assertEquals(kind, request.path("paymentKind").asText());
            assertFalse(request.path("description").asText().isBlank());
        }
    }

    @Test
    void preservesUpstreamStatusAndMessage() {
        for (int code : new int[]{400, 403, 409, 429, 500, 503}) {
            status = code;
            response = "{\"message\":\"Không thể tạo thanh toán\"}";
            var error = assertThrows(PaymentClient.PaymentServiceException.class, () -> authorize("DEPOSIT"));
            assertEquals(code, error.getStatusCode().value());
            assertEquals("Không thể tạo thanh toán", error.getReason());
        }
    }

    @Test
    void invalidResponseAndConnectionFailureNeverInventLink() {
        for (String invalid : new String[]{"not-json", "{}", "{\"status\":\"PENDING\"}"}) {
            response = invalid;
            assertThrows(PaymentClient.PaymentServiceException.class, () -> authorize("DEPOSIT"));
        }
        server.stop(0);
        var error = assertThrows(PaymentClient.PaymentServiceException.class, () -> authorize("SHORTFALL"));
        assertEquals(503, error.getStatusCode().value());
    }
}
