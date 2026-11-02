package com.prestigeplanner.order.unit;

import com.prestigeplanner.order.dto.request.RegisterEventRequest;
import com.prestigeplanner.order.dto.request.TicketSelectionRequest;
import com.prestigeplanner.order.dto.response.PaymentCancellationResponse;
import com.prestigeplanner.order.repository.RegistrationRepository;
import com.prestigeplanner.order.service.OrderApplicationService;
import com.prestigeplanner.order.service.PaymentProvider;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * A payment failure used to roll back the order row while ticket-service kept the seat hold:
 * order-service's cleanup job only sees rows that exist, so the seats vanished from inventory with no
 * owner. The failure path must release them before the transaction unwinds.
 */
class OrderRegistrationPaymentCompensationTest {
    @Test
    void releasesTicketInventoryAndClosesThePossibleLinkWhenAuthorizationFails() throws Exception {
        UUID eventId = UUID.randomUUID();
        UUID attendeeId = UUID.randomUUID();
        UUID registrationId = UUID.randomUUID();
        UUID ticketTypeId = UUID.randomUUID();
        List<String> actions = Collections.synchronizedList(new ArrayList<>());
        HttpServer server = server(eventId, ticketTypeId, registrationId, actions);
        server.start();

        try {
            RegistrationRepository store = mock(RegistrationRepository.class);
            PaymentProvider payment = mock(PaymentProvider.class);
            when(store.insert(any(), any(), any(), any(), any(), any(), any(), any()))
                    .thenReturn(registrationId);
            when(store.items(registrationId))
                    .thenReturn(List.of(new TicketSelectionRequest(ticketTypeId, 1)));
            when(payment.authorize(any(), any(), any(), any(), any(), any()))
                    .thenThrow(new IllegalStateException("payment-service is down"));
            when(payment.cancel(eq(registrationId), any()))
                    .thenReturn(new PaymentCancellationResponse("NO_PAYMENT", "nothing to cancel"));

            MockEnvironment env = new MockEnvironment()
                    .withProperty("prestigeplanner.order.ticket-service-url", base(server))
                    .withProperty("prestigeplanner.order.event-service-url", base(server));
            OrderApplicationService service = new OrderApplicationService(store, payment, env);

            assertThatThrownBy(() -> service.register(eventId, attendeeId, "Alice", "alice@example.test",
                    new RegisterEventRequest(List.of(new TicketSelectionRequest(ticketTypeId, 1)), null, null)))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("payment-service is down");

            assertThat(actions).contains("release");
            verify(payment).cancel(registrationId, "Payment authorization failed during registration");
        } finally {
            server.stop(0);
        }
    }

    private static HttpServer server(UUID eventId, UUID ticketTypeId, UUID registrationId,
                                     List<String> actions) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String json;
            if (path.endsWith("/ownership")) {
                json = """
                        {"eventId":"%s","organizerId":"%s","title":"Launch event","status":"PUBLISHED",
                         "isSalesActive":true,"startDate":"2030-01-01T00:00:00Z","maxAttendees":100}
                        """.formatted(eventId, UUID.randomUUID());
            } else if (path.endsWith("/quote")) {
                json = """
                        {"eventId":"%s","tickets":[{"ticketTypeId":"%s","name":"VIP","price":10.00,
                         "maxPerOrder":10,"availableQuantity":50,"active":true}],"totalAmount":10.00}
                        """.formatted(eventId, ticketTypeId);
            } else if (path.endsWith("/release")) {
                actions.add("release");
                json = "[]";
            } else if (path.endsWith("/issue")) {
                json = "[]";
            } else {
                json = """
                        {"itemsMatch":true,"qrComplete":true,"tickets":[{"id":"%s","ticketCode":"TKT-1",
                         "status":"PENDING"}]}
                        """.formatted(UUID.randomUUID());
            }
            byte[] body = json.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        return server;
    }

    private static String base(HttpServer server) {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }
}
