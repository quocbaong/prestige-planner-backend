package com.prestigeplanner.order.unit;

import com.prestigeplanner.order.dto.request.*;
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
    void inventoryAndQrArePreparedBeforeCaptureAndActivationPrecedesOrderConfirmation(int amount) throws Exception {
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
        doAnswer(inv -> { actions.add("capture"); return null; }).when(payment).capture(id);
        when(store.confirm(id)).thenAnswer(inv -> { actions.add("confirm-order"); registration.put("status", "CONFIRMED"); return 1; });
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
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            var env = new MockEnvironment().withProperty("prestigeplanner.order.ticket-service-url", base)
                    .withProperty("prestigeplanner.order.event-service-url", base);
            var service = new OrderApplicationService(store, payment, env);
            assertThat(service.confirm(event, id, attendee).getStatus()).isEqualTo("CONFIRMED");
            if (amount == 0) assertThat(actions).containsExactly("prepare:maxAttendees=7", "activate", "confirm-order");
            else assertThat(actions).containsExactly("prepare:maxAttendees=7", "capture", "activate", "confirm-order");
            // A repeated confirmation does not charge or emit another confirmation.
            service.confirm(event, id, attendee);
            verify(store, times(1)).confirm(id);
            verify(payment, times(amount == 0 ? 0 : 1)).capture(id);
        } finally { server.stop(0); }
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
            var env = new MockEnvironment().withProperty("prestigeplanner.order.event-service-url", "http://127.0.0.1:" + server.getAddress().getPort());
            var service = new OrderApplicationService(store, mock(PaymentProvider.class), env);
            var request = new RegisterEventRequest(List.of(new TicketSelectionRequest(UUID.randomUUID(), 1)), null, null);
            assertThatThrownBy(() -> service.register(UUID.randomUUID(), UUID.randomUUID(), "A", "a@test", request))
                    .isInstanceOf(ResponseStatusException.class).hasMessageContaining("deadline");
            verifyNoInteractions(store);
        } finally { server.stop(0); }
    }

    @Test
    void captureFailureNeverActivatesTicketsOrConfirmsOrder() throws Exception {
        var store = mock(RegistrationRepository.class);
        var payment = mock(PaymentProvider.class);
        UUID event = UUID.randomUUID(), id = UUID.randomUUID(), attendee = UUID.randomUUID();
        when(store.registration(id)).thenReturn(Map.of("event_id", event, "attendee_id", attendee, "status", "PENDING", "final_amount", BigDecimal.TEN));
        when(store.items(id)).thenReturn(List.of(new TicketSelectionRequest(UUID.randomUUID(), 1)));
        doThrow(new IllegalStateException("capture unavailable")).when(payment).capture(id);
        List<String> paths = Collections.synchronizedList(new ArrayList<>());
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            paths.add(exchange.getRequestURI().getPath());
            byte[] body = "{\"itemsMatch\":true,\"qrComplete\":true,\"tickets\":[]}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body); exchange.close();
        });
        server.start();
        try {
            var env = new MockEnvironment().withProperty("prestigeplanner.order.ticket-service-url", "http://127.0.0.1:" + server.getAddress().getPort());
            var service = new OrderApplicationService(store, payment, env);
            assertThatThrownBy(() -> service.confirm(event, id, attendee)).hasMessage("capture unavailable");
            verify(store, never()).confirm(id);
            assertThat(paths).noneMatch(path -> path.endsWith("/activate"));
        } finally { server.stop(0); }
    }
}
