package com.prestigeplanner.order.unit;

import com.prestigeplanner.order.dto.request.RegisterEventRequest;
import com.prestigeplanner.order.dto.request.TicketSelectionRequest;
import com.prestigeplanner.order.dto.response.PaymentCancellationResponse;
import com.prestigeplanner.order.entity.Registration;
import com.prestigeplanner.order.exception.OrderApiException;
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
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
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
            when(store.registration(registrationId)).thenReturn(Map.of("status", "PENDING",
                    "final_amount", new BigDecimal("10.00"), "attendee_id", attendeeId));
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
            // The row was committed on its own transaction, so it must not be left PENDING behind the error.
            verify(store).cancelAbandoned(registrationId);
        } finally {
            server.stop(0);
        }
    }

    /**
     * A cancelled event used to leave paid orders confirmed with nobody owing the attendee anything,
     * and orders still waiting for money holding seats with a live payment link.
     */
    @Test
    void cancellingAnEventCancelsWaitingOrdersAndTurnsPaidOnesIntoFrozenRefunds() throws Exception {
        UUID eventId = UUID.randomUUID();
        UUID pending = UUID.randomUUID();
        UUID paid = UUID.randomUUID();
        UUID free = UUID.randomUUID();
        List<String> actions = Collections.synchronizedList(new ArrayList<>());
        HttpServer server = server(eventId, UUID.randomUUID(), pending, actions);
        server.start();
        try {
            RegistrationRepository store = mock(RegistrationRepository.class);
            PaymentProvider payment = mock(PaymentProvider.class);
            when(store.findByEventIdAndStatusIn(eventId, List.of("PENDING", "CONFIRMED"))).thenReturn(List.of(
                    Registration.builder().id(pending).eventId(eventId).status("PENDING")
                            .finalAmount(new BigDecimal("10.00")).build(),
                    Registration.builder().id(paid).eventId(eventId).status("CONFIRMED")
                            .finalAmount(new BigDecimal("25.00")).build(),
                    Registration.builder().id(free).eventId(eventId).status("CONFIRMED")
                            .finalAmount(BigDecimal.ZERO).build()));
            when(store.cancel(pending)).thenReturn(1);
            when(payment.cancel(eq(pending), any()))
                    .thenReturn(new PaymentCancellationResponse("CANCELLED", "link closed"));
            when(payment.holdForRefund(eq(paid), any())).thenReturn("REFUND_PENDING");
            MockEnvironment env = new MockEnvironment()
                    .withProperty("prestigeplanner.order.ticket-service-url", base(server));

            new OrderApplicationService(store, payment, env).cancelForEvent(eventId, "Suspended by admin");

            // One release per booking: the waiting one, and both confirmed ones (paid and free), whose
            // unused tickets used to stay ACTIVE on a cancelled event.
            assertThat(actions).containsExactly("release", "release", "release");
            verify(payment).cancel(eq(pending), any());
            verify(store).refundRequired(eq(paid), eq(new BigDecimal("25.00")), startsWith("Event cancelled"));
            verify(payment).holdForRefund(eq(paid), startsWith("Event cancelled"));
            verify(store, never()).refundRequired(eq(free), any(), any());
            verify(store, never()).refundRequired(eq(pending), any(), any());
            verify(store).cancelConfirmed(eq(paid), any());
            verify(store).cancelConfirmed(eq(free), any());
            verify(store, never()).cancelConfirmed(eq(pending), any());
        } finally {
            server.stop(0);
        }
    }

    /** Money that arrives after cancellation is owed back, so its escrow must leave the release path. */
    @Test
    void aPaymentAfterCancellationFreezesItsEscrowWithTheRefundItem() {
        UUID registrationId = UUID.randomUUID();
        RegistrationRepository store = mock(RegistrationRepository.class);
        PaymentProvider payment = mock(PaymentProvider.class);
        when(store.registration(registrationId)).thenReturn(
                Map.of("status", "CANCELLED", "final_amount", new BigDecimal("40.00")));
        when(payment.holdForRefund(eq(registrationId), any())).thenReturn("REFUND_PENDING");

        new OrderApplicationService(store, payment, new MockEnvironment()).completeAfterPayment(registrationId);

        verify(store).refundRequired(eq(registrationId), eq(new BigDecimal("40.00")), any());
        verify(payment).holdForRefund(eq(registrationId), any());
    }

    /**
     * Two attendees racing for the last seat of a priced event both used to get a payment link, because a
     * priced booking only checked the stock and reserved nothing until the money arrived. The seat is now
     * held (ticket-service's locked prepare) before the link is minted, so the loser is told "sold out"
     * before paying instead of paying for a seat that no longer exists.
     */
    @Test
    void aPricedBookingThatCannotHoldItsSeatGetsNoPaymentLink() throws Exception {
        List<String> actions = Collections.synchronizedList(new ArrayList<>());
        UUID registrationId = UUID.randomUUID();
        HttpServer server = holdServer("prepare", actions);
        server.start();
        try {
            RegistrationRepository store = mock(RegistrationRepository.class);
            PaymentProvider payment = mock(PaymentProvider.class);
            OrderApplicationService service = pricedBooking(registrationId, store, payment, server);

            assertThatThrownBy(() -> service.register(UUID.randomUUID(), UUID.randomUUID(), "Bob", "bob@example.test",
                    new RegisterEventRequest(List.of(new TicketSelectionRequest(UUID.randomUUID(), 1)), null, null)))
                    .isInstanceOfSatisfying(OrderApiException.class,
                            e -> assertThat(e.getCode()).isEqualTo("FULFILLMENT_CAPACITY_CONFLICT"));

            assertThat(actions).containsExactly("issue", "prepare", "release");
            verify(payment, never()).authorize(any(), any(), any(), any(), any(), any());
            verify(store).cancelAbandoned(registrationId);
        } finally {
            server.stop(0);
        }
    }

    /**
     * Bug 12: ticket-service answered too slowly while issuing, the attendee got an error, yet the order
     * row stayed PENDING in "my tickets" with whatever ticket-service had issued meanwhile.
     */
    @Test
    void aBookingWhoseTicketsCannotBeIssuedIsReleasedAndCancelled() throws Exception {
        List<String> actions = Collections.synchronizedList(new ArrayList<>());
        UUID registrationId = UUID.randomUUID();
        HttpServer server = holdServer("issue", actions);
        server.start();
        try {
            RegistrationRepository store = mock(RegistrationRepository.class);
            PaymentProvider payment = mock(PaymentProvider.class);
            OrderApplicationService service = pricedBooking(registrationId, store, payment, server);

            assertThatThrownBy(() -> service.register(UUID.randomUUID(), UUID.randomUUID(), "Bob", "bob@example.test",
                    new RegisterEventRequest(List.of(new TicketSelectionRequest(UUID.randomUUID(), 1)), null, null)))
                    .isInstanceOf(org.springframework.web.client.HttpServerErrorException.class);

            assertThat(actions).containsExactly("issue", "release");
            verify(store).cancelAbandoned(registrationId);
            verify(payment, never()).authorize(any(), any(), any(), any(), any(), any());
        } finally {
            server.stop(0);
        }
    }

    /**
     * Bug 12, second half: the booking failed and its seats were handed back, but the payment link it left
     * behind was paid. Activation answered 409 on every redelivery until Kafka dropped the message, so the
     * attendee had paid for nothing and no refund existed. The money must become a refund item instead.
     */
    @Test
    void aPaymentForAPendingBookingWhoseSeatsWereReleasedBecomesARefundNotATicket() throws Exception {
        List<String> actions = Collections.synchronizedList(new ArrayList<>());
        UUID registrationId = UUID.randomUUID();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            actions.add(path.substring(path.lastIndexOf('/') + 1));
            byte[] body = """
                    {"itemsMatch":true,"qrComplete":false,"tickets":[{"id":"%s","ticketCode":"TKT-1",
                     "status":"CANCELLED"}]}
                    """.formatted(UUID.randomUUID()).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            RegistrationRepository store = mock(RegistrationRepository.class);
            PaymentProvider payment = mock(PaymentProvider.class);
            when(store.registration(registrationId)).thenReturn(Map.of("status", "PENDING",
                    "final_amount", new BigDecimal("30.00"), "event_id", UUID.randomUUID()));
            when(store.items(registrationId)).thenReturn(List.of(new TicketSelectionRequest(UUID.randomUUID(), 1)));
            when(payment.holdForRefund(eq(registrationId), any())).thenReturn("REFUND_PENDING");
            MockEnvironment env = new MockEnvironment()
                    .withProperty("prestigeplanner.order.ticket-service-url", base(server))
                    .withProperty("prestigeplanner.order.event-service-url", base(server));

            new OrderApplicationService(store, payment, env).completeAfterPayment(registrationId);

            assertThat(actions).containsOnly("fulfillment-state");
            verify(store).cancel(registrationId);
            verify(store, never()).confirm(any());
            verify(store).refundRequired(eq(registrationId), eq(new BigDecimal("30.00")), any());
            verify(payment).holdForRefund(eq(registrationId), any());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void aPricedBookingHoldsItsSeatBeforeThePaymentLinkIsMinted() throws Exception {
        List<String> actions = Collections.synchronizedList(new ArrayList<>());
        UUID registrationId = UUID.randomUUID();
        HttpServer server = holdServer(null, actions);
        server.start();
        try {
            PaymentProvider payment = mock(PaymentProvider.class);
            when(payment.authorize(any(), any(), any(), any(), any(), any())).thenAnswer(call -> {
                actions.add("authorize");
                throw new IllegalStateException("stop after the link request");
            });
            OrderApplicationService service =
                    pricedBooking(registrationId, mock(RegistrationRepository.class), payment, server);

            assertThatThrownBy(() -> service.register(UUID.randomUUID(), UUID.randomUUID(), "Alice", "alice@example.test",
                    new RegisterEventRequest(List.of(new TicketSelectionRequest(UUID.randomUUID(), 1)), null, null)))
                    .hasMessageContaining("stop after the link request");

            // The held seat is given back when the link cannot be created.
            assertThat(actions).containsExactly("issue", "prepare", "authorize", "release");
        } finally {
            server.stop(0);
        }
    }

    private static OrderApplicationService pricedBooking(UUID registrationId, RegistrationRepository store,
                                                         PaymentProvider payment, HttpServer server) {
        when(store.insert(any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(registrationId);
        when(store.items(registrationId)).thenReturn(List.of(new TicketSelectionRequest(UUID.randomUUID(), 1)));
        when(store.registration(registrationId)).thenReturn(Map.of("status", "PENDING",
                "final_amount", new BigDecimal("10.00"), "attendee_id", UUID.randomUUID()));
        when(payment.cancel(any(), any())).thenReturn(new PaymentCancellationResponse("NO_PAYMENT", "nothing"));
        MockEnvironment env = new MockEnvironment()
                .withProperty("prestigeplanner.order.ticket-service-url", base(server))
                .withProperty("prestigeplanner.order.event-service-url", base(server));
        return new OrderApplicationService(store, payment, env);
    }

    /**
     * ticket-service with one seat left: prepare either takes it or answers the real 409 body
     * ({@code failing = "prepare"}); {@code failing = "issue"} makes issuing answer 503.
     */
    private static HttpServer holdServer(String failing, List<String> actions) throws Exception {
        java.util.concurrent.atomic.AtomicBoolean held = new java.util.concurrent.atomic.AtomicBoolean();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            int status = 200;
            String json;
            if (path.endsWith("/ownership")) {
                json = """
                        {"eventId":"%s","organizerId":"%s","title":"Launch event","status":"PUBLISHED",
                         "isSalesActive":true,"startDate":"2030-01-01T00:00:00Z","maxAttendees":100}
                        """.formatted(UUID.randomUUID(), UUID.randomUUID());
            } else if (path.endsWith("/quote")) {
                json = """
                        {"tickets":[{"ticketTypeId":"%s","name":"VIP","price":10.00,"maxPerOrder":10,
                         "availableQuantity":1,"active":true}],"totalAmount":10.00}
                        """.formatted(UUID.randomUUID());
            } else if (path.endsWith("/issue")) {
                actions.add("issue");
                if ("issue".equals(failing)) {
                    status = 503;
                    json = "{\"code\":\"TICKET_INTERNAL_ERROR\",\"message\":\"Service unavailable\"}";
                } else {
                    json = "[]";
                }
            } else if (path.endsWith("/prepare")) {
                actions.add("prepare");
                if ("prepare".equals(failing)) {
                    status = 409;
                    json = "{\"code\":\"FULFILLMENT_CAPACITY_CONFLICT\",\"message\":\"Not enough tickets remain\"}";
                } else {
                    held.set(true);
                    json = "[]";
                }
            } else if (path.endsWith("/release")) {
                actions.add("release");
                json = "[]";
            } else {
                json = """
                        {"itemsMatch":true,"qrComplete":%s,"tickets":[{"id":"%s","ticketCode":"TKT-1",
                         "status":"PENDING"}]}
                        """.formatted(held.get(), UUID.randomUUID());
            }
            byte[] body = json.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        return server;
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
