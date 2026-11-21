package com.prestigeplanner.order.unit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.prestigeplanner.order.dto.request.*;
import com.prestigeplanner.order.dto.response.*;
import com.prestigeplanner.order.exception.IdempotencyClaimLostException;
import com.prestigeplanner.order.repository.RegistrationRepository;
import com.prestigeplanner.order.service.OrderApplicationService;
import com.prestigeplanner.order.service.PaymentProvider;
import com.prestigeplanner.order.validation.CanonicalTicketLines;
import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Two requests that share an {@code Idempotency-Key} race for the claim. Only one
 * wins; the loser must be answered with the winner's order, never with a 500.
 */
class OrderIdempotencyRecoveryTest {
    private static final String KEY = "idem-race-key";
    private static final String PAYMENT_URL =
            "https://pay.payos.vn/web/winner-checkout";

    private final UUID eventId = UUID.randomUUID();
    private final UUID attendeeId = UUID.randomUUID();
    private final UUID winnerId = UUID.randomUUID();
    private final UUID organizerId = UUID.randomUUID();
    private final UUID ticketTypeId = UUID.randomUUID();

    private HttpServer server;
    private RegistrationRepository store;
    private PaymentProvider payment;
    private OrderApplicationService service;
    private RegisterEventRequest request;
    private String hash;

    @BeforeEach
    void setUp() throws Exception {
        request =
                new RegisterEventRequest(
                        List.of(new TicketSelectionRequest(ticketTypeId, 2)), null, null);
        hash =
                CanonicalTicketLines.orderHash(
                        attendeeId, eventId, request.getTickets(), null, null);

        server = HttpServer.create(new InetSocketAddress(0), 0);
        json(
                "/api/v1/internal/events/" + eventId + "/ownership",
                """
                {"eventId":"%s","organizerId":"%s","title":"Launch event","slug":"launch-event",
                 "status":"PUBLISHED","isSalesActive":true,"startDate":"2030-01-01T00:00:00Z",
                 "maxAttendees":100}
                """
                        .formatted(eventId, organizerId));
        json(
                "/api/v1/internal/ticket-types/quote",
                """
                {"eventId":"%s","tickets":[{"ticketTypeId":"%s","name":"VIP","price":125.50,
                 "maxPerOrder":10,"availableQuantity":50,"active":true}],"totalAmount":251.00}
                """
                        .formatted(eventId, ticketTypeId));
        json(
                "/api/v1/internal/tickets/fulfillment-state",
                // The winner's register already held its seats, which is what lets it hand out the link.
                "{\"itemsMatch\":true,\"qrComplete\":true,\"tickets\":[]}");
        server.start();

        store = mock(RegistrationRepository.class);
        payment = mock(PaymentProvider.class);
        MockEnvironment env =
                new MockEnvironment()
                        .withProperty(
                                "prestigeplanner.order.ticket-service-url",
                                "http://127.0.0.1:" + server.getAddress().getPort())
                        .withProperty(
                                "prestigeplanner.order.event-service-url",
                                "http://127.0.0.1:" + server.getAddress().getPort());
        service = new OrderApplicationService(store, payment, env);

        when(store.insertWithIdempotency(
                        any(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenThrow(new IdempotencyClaimLostException());
        when(store.registration(winnerId)).thenReturn(winnerRegistration());
        when(store.storedOrderHash(any())).thenReturn(hash);
        when(store.items(winnerId))
                .thenReturn(List.of(new TicketSelectionRequest(ticketTypeId, 2)));
        when(payment.authorize(any(), any(), any(), any(), any(), any()))
                .thenReturn(
                        PaymentAuthorizationResponse.builder().paymentUrl(PAYMENT_URL).build());
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    @Test
    void registerReturnsWinnersOrderWhenIdempotencyClaimIsLostConcurrently() {
        when(store.idempotency(attendeeId, KEY))
                .thenReturn(Optional.empty(), Optional.of(claim(winnerId)));

        RegistrationDetailResponse result =
                service.register(eventId, attendeeId, "Alice", "alice@example.com", KEY, request);

        assertThat(result.getId()).isEqualTo(winnerId);
        assertThat(result.getPaymentUrl()).isEqualTo(PAYMENT_URL);
    }

    @Test
    void registerReportsConflictWhenWinningRequestHasNotAttachedItsOrderYet() {
        when(store.idempotency(attendeeId, KEY))
                .thenReturn(Optional.empty(), Optional.of(claim(null)));

        assertThatThrownBy(
                        () ->
                                service.register(
                                        eventId,
                                        attendeeId,
                                        "Alice",
                                        "alice@example.com",
                                        KEY,
                                        request))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(
                        e -> {
                            ResponseStatusException x = (ResponseStatusException) e;
                            assertThat(x.getStatusCode().value()).isEqualTo(409);
                            assertThat(x.getReason()).isEqualTo("IDEMPOTENCY_IN_PROGRESS");
                        });
    }

    private Map<String, Object> claim(UUID registrationId) {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("attendee_id", attendeeId);
        values.put("idempotency_key", KEY);
        values.put("request_hash", hash);
        values.put("registration_id", registrationId);
        values.put("status", registrationId == null ? "IN_PROGRESS" : "COMPLETED");
        return values;
    }

    private Map<String, Object> winnerRegistration() {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("id", winnerId);
        values.put("event_id", eventId);
        values.put("attendee_id", attendeeId);
        values.put("attendee_name", "Alice");
        values.put("attendee_email", "alice@example.com");
        values.put("status", "PENDING");
        values.put("total_amount", new BigDecimal("251.00"));
        values.put("discount_amount", BigDecimal.ZERO);
        values.put("final_amount", new BigDecimal("251.00"));
        return values;
    }

    private void json(String path, String body) {
        server.createContext(
                path,
                exchange -> {
                    byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().add("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, bytes.length);
                    exchange.getResponseBody().write(bytes);
                    exchange.close();
                });
    }
}
