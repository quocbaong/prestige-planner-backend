package com.prestigeplanner.order.unit;

import com.prestigeplanner.order.dto.request.*;
import com.prestigeplanner.order.dto.response.PaymentCancellationResponse;
import com.prestigeplanner.order.dto.response.RegistrationDetailResponse;
import com.prestigeplanner.order.repository.RegistrationRepository;
import com.prestigeplanner.order.service.*;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.web.server.ResponseStatusException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.math.BigDecimal;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class BookingValidationTest {
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints = {0, 10})
    void onlyAFreeBookingConfirmsOnTheRequestThatAsks(int amount) throws Exception {
        var store = mock(RegistrationRepository.class);
        var payment = mock(PaymentProvider.class);
        UUID event = UUID.randomUUID(), id = UUID.randomUUID(), attendee = UUID.randomUUID(), ticketId = UUID.randomUUID();
        Map<String, Object> registration = new HashMap<>(Map.of("id", id, "event_id", event, "attendee_id", attendee,
                "status", "PENDING", "final_amount", BigDecimal.valueOf(amount)));
        when(store.registration(id)).thenAnswer(inv -> new HashMap<>(registration));
        when(store.items(id)).thenReturn(List.of(new TicketSelectionRequest(UUID.randomUUID(), 1)));
        List<String> actions = Collections.synchronizedList(new ArrayList<>());
        var prepared = new java.util.concurrent.atomic.AtomicBoolean();
        var active = new java.util.concurrent.atomic.AtomicBoolean();
        when(store.confirm(id)).thenAnswer(inv -> { actions.add("confirm-order"); registration.put("status", "CONFIRMED"); return 1; });
        HttpServer server = fulfillmentServer(actions, prepared, active, ticketId);
        try {
            var service = new OrderApplicationService(store, payment, environment(server));
            RegistrationDetailResponse response = service.confirm(event, id, attendee);
            if (amount == 0) {
                assertThat(response.getStatus()).isEqualTo("CONFIRMED");
                assertThat(actions).containsExactly("prepare:maxAttendees=7", "activate", "confirm-order");
            } else {
                // A priced booking may only be prepared here: no money has arrived, so the tickets stay
                // unusable and the order stays PENDING until the gateway's webhook is verified.
                assertThat(response.getStatus()).isEqualTo("PENDING");
                assertThat(actions).containsExactly("prepare:maxAttendees=7");
            }
            // A repeated confirmation does not charge, activate or emit another confirmation.
            service.confirm(event, id, attendee);
            verify(store, times(amount == 0 ? 1 : 0)).confirm(id);
        } finally { server.stop(0); }
    }

    @Test
    void thePaymentEventCompletesAPaidBookingExactlyOnce() throws Exception {
        var store = mock(RegistrationRepository.class);
        var payment = mock(PaymentProvider.class);
        UUID event = UUID.randomUUID(), id = UUID.randomUUID(), attendee = UUID.randomUUID(), ticketId = UUID.randomUUID();
        Map<String, Object> registration = new HashMap<>(Map.of("id", id, "event_id", event, "attendee_id", attendee,
                "status", "PENDING", "final_amount", BigDecimal.TEN));
        when(store.registration(id)).thenAnswer(inv -> new HashMap<>(registration));
        when(store.items(id)).thenReturn(List.of(new TicketSelectionRequest(UUID.randomUUID(), 1)));
        List<String> actions = Collections.synchronizedList(new ArrayList<>());
        var prepared = new java.util.concurrent.atomic.AtomicBoolean();
        var active = new java.util.concurrent.atomic.AtomicBoolean();
        when(store.confirm(id)).thenAnswer(inv -> { actions.add("confirm-order"); registration.put("status", "CONFIRMED"); return 1; });
        HttpServer server = fulfillmentServer(actions, prepared, active, ticketId);
        try {
            var service = new OrderApplicationService(store, payment, environment(server));

            service.confirm(event, id, attendee);
            assertThat(actions).containsExactly("prepare:maxAttendees=7");
            verify(store, never()).confirm(id);

            service.completeAfterPayment(id);
            assertThat(actions).containsExactly("prepare:maxAttendees=7", "activate", "confirm-order");
            verify(store, times(1)).outbox(any(), eq(id), eq("registration.confirmed"), any(), any(), any());

            // A redelivered payment event finds an accepted booking and must not confirm it again.
            service.completeAfterPayment(id);
            verify(store, times(1)).confirm(id);
            verify(store, times(1)).outbox(any(), eq(id), eq("registration.confirmed"), any(), any(), any());
        } finally { server.stop(0); }
    }

    @Test
    void cancellingAPendingRegistrationClosesItsPaymentLink() throws Exception {
        var store = mock(RegistrationRepository.class);
        var payment = mock(PaymentProvider.class);
        UUID event = UUID.randomUUID(), id = UUID.randomUUID(), attendee = UUID.randomUUID();
        Map<String, Object> registration = new HashMap<>(Map.of("id", id, "event_id", event, "attendee_id", attendee,
                "status", "PENDING", "final_amount", BigDecimal.TEN));
        when(store.registration(id)).thenAnswer(inv -> new HashMap<>(registration));
        when(store.cancel(id)).thenAnswer(inv -> { registration.put("status", "CANCELLED"); return 1; });
        when(payment.cancel(id, "Registration cancelled"))
                .thenReturn(new PaymentCancellationResponse("CANCELLED", "Payment link cancelled"));
        HttpServer server = fulfillmentServer(Collections.synchronizedList(new ArrayList<>()),
                new java.util.concurrent.atomic.AtomicBoolean(), new java.util.concurrent.atomic.AtomicBoolean(), UUID.randomUUID());
        try {
            var service = new OrderApplicationService(store, payment, environment(server));

            RegistrationDetailResponse response = service.cancel(event, id, attendee);

            assertThat(response.getStatus()).isEqualTo("CANCELLED");
            verify(store).cancel(id);
            verify(payment).cancel(id, "Registration cancelled");
            verify(store, never()).refundRequired(any(), any(), any());
        } finally { server.stop(0); }
    }

    @Test
    void aFailedPaymentCancelsTheStillPendingRegistration() throws Exception {
        var store = mock(RegistrationRepository.class);
        var payment = mock(PaymentProvider.class);
        UUID event = UUID.randomUUID(), id = UUID.randomUUID(), attendee = UUID.randomUUID();
        Map<String, Object> registration = new HashMap<>(Map.of("id", id, "event_id", event, "attendee_id", attendee,
                "status", "PENDING", "final_amount", BigDecimal.TEN));
        when(store.registration(id)).thenAnswer(inv -> new HashMap<>(registration));
        when(store.cancel(id)).thenAnswer(inv -> { registration.put("status", "CANCELLED"); return 1; });
        when(payment.cancel(id, "Registration expired"))
                .thenReturn(new PaymentCancellationResponse("CANCELLED", "Payment link cancelled"));
        HttpServer server = fulfillmentServer(Collections.synchronizedList(new ArrayList<>()),
                new java.util.concurrent.atomic.AtomicBoolean(), new java.util.concurrent.atomic.AtomicBoolean(),
                UUID.randomUUID());
        try {
            var service = new OrderApplicationService(store, payment, environment(server));

            service.cancelAfterPaymentFailure(id);

            assertThat(registration.get("status")).isEqualTo("CANCELLED");
            verify(store).cancel(id);
            verify(payment).cancel(id, "Registration expired");
        } finally { server.stop(0); }
    }

    @Test
    void aPaymentThatArrivesAfterCancellationBecomesARefundWorkItem() {
        var store = mock(RegistrationRepository.class);
        var payment = mock(PaymentProvider.class);
        UUID id = UUID.randomUUID();
        when(store.registration(id)).thenReturn(new HashMap<>(Map.of(
                "id", id, "status", "CANCELLED", "final_amount", BigDecimal.TEN)));
        var service = new OrderApplicationService(store, payment, new MockEnvironment());

        service.completeAfterPayment(id);

        verify(store).refundRequired(eq(id), eq(BigDecimal.TEN),
                eq("Payment received after the registration was cancelled"));
        verify(store, never()).confirm(id);
    }

    @Test
    void aRefundSignalUsesTheActualPaidAmountAndNeverConfirmsTheBooking() {
        var store = mock(RegistrationRepository.class);
        var payment = mock(PaymentProvider.class);
        UUID id = UUID.randomUUID();
        when(store.registration(id)).thenReturn(new HashMap<>(Map.of(
                "id", id, "status", "CANCELLED", "final_amount", BigDecimal.TEN)));
        var service = new OrderApplicationService(store, payment, new MockEnvironment());

        service.refundAfterPayment(id, new BigDecimal("12.34"),
                "Payment received after cancellation with an amount mismatch");

        verify(store).refundRequired(eq(id), eq(new BigDecimal("12.34")),
                eq("Payment received after cancellation with an amount mismatch"));
        verify(store, never()).confirm(id);
    }

    @Test
    void unsupportedCouponIsRejectedBeforeCreatingOrder() {
        var store = mock(RegistrationRepository.class);
        var service = new OrderApplicationService(store, mock(PaymentProvider.class), new MockEnvironment());
        var request = new RegisterEventRequest(List.of(new TicketSelectionRequest(UUID.randomUUID(), 1)), "SAVE20", null);
        assertThatThrownBy(() -> service.register(UUID.randomUUID(), UUID.randomUUID(), "A", "a@test", request))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("Coupon");
        verifyNoInteractions(store);
    }

    @Test
    void expiredDeadlineIsRejectedBeforeQuoteOrPersistence() throws Exception {
        var store = mock(RegistrationRepository.class);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            byte[] body = "{\"status\":\"PUBLISHED\",\"isSalesActive\":true,\"registrationDeadline\":\"2000-01-01T00:00:00Z\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body); exchange.close();
        });
        server.start();
        try {
            var service = new OrderApplicationService(store, mock(PaymentProvider.class), environment(server));
            var request = new RegisterEventRequest(List.of(new TicketSelectionRequest(UUID.randomUUID(), 1)), null, null);
            assertThatThrownBy(() -> service.register(UUID.randomUUID(), UUID.randomUUID(), "A", "a@test", request))
                    .isInstanceOf(ResponseStatusException.class).hasMessageContaining("deadline");
            verifyNoInteractions(store);
        } finally { server.stop(0); }
    }

    /**
     * Stands in for ticket-service and event-service: it records what order-service asked for and
     * reports tickets as ACTIVE only once activation really arrived.
     */
    private static HttpServer fulfillmentServer(
            List<String> actions, java.util.concurrent.atomic.AtomicBoolean prepared,
            java.util.concurrent.atomic.AtomicBoolean active, UUID ticketId) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String json;
            if (path.endsWith("/ownership")) {
                json = "{\"status\":\"PUBLISHED\",\"isSalesActive\":true,\"maxAttendees\":7}";
            } else if (path.endsWith("/prepare")) {
                actions.add("prepare:" + exchange.getRequestURI().getQuery());
                prepared.set(true); json = "[]";
            } else if (path.endsWith("/activate")) {
                actions.add("activate"); active.set(true); json = "[]";
            } else if (path.endsWith("/release")) {
                json = "[]";
            } else {
                json = "{\"itemsMatch\":true,\"qrComplete\":" + prepared.get()
                        + ",\"tickets\":[{\"id\":\"" + ticketId + "\",\"ticketCode\":\"TKT-1\",\"status\":\""
                        + (active.get() ? "ACTIVE" : "PENDING") + "\"}]}";
            }
            byte[] body = json.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body); exchange.close();
        });
        server.start();
        return server;
    }

    private static MockEnvironment environment(HttpServer server) {
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        return new MockEnvironment()
                .withProperty("prestigeplanner.order.ticket-service-url", base)
                .withProperty("prestigeplanner.order.event-service-url", base);
    }
}
