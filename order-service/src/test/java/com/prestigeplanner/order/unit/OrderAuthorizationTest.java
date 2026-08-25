package com.prestigeplanner.order.unit;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

import com.prestigeplanner.order.config.*;
import com.prestigeplanner.order.dto.request.*;
import com.prestigeplanner.order.dto.response.*;
import com.prestigeplanner.order.repository.RegistrationRepository;
import com.prestigeplanner.order.service.*;
import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.web.server.ResponseStatusException;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;

class OrderAuthorizationTest {
    @Test
    void attendeeCannotConfirmAnotherAttendeesRegistration() {
        RegistrationRepository store = mock(RegistrationRepository.class);
        UUID eventId = UUID.randomUUID(),
                registrationId = UUID.randomUUID(),
                owner = UUID.randomUUID(),
                other = UUID.randomUUID();
        when(store.registration(registrationId))
                .thenReturn(Map.of("event_id", eventId, "attendee_id", owner, "status", "PENDING"));
        OrderApplicationService service =
                new OrderApplicationService(
                        store, mock(PaymentProvider.class), new MockEnvironment());
        assertThatThrownBy(() -> service.confirm(eventId, registrationId, other))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(
                        e -> {
                            ResponseStatusException x = (ResponseStatusException) e;
                            org.assertj.core.api.Assertions.assertThat(x.getStatusCode().value())
                                    .isEqualTo(403);
                        });
        verify(store, never()).confirm(registrationId);
    }

    @Test
    void organizerWhoDoesNotOwnEventIsForbidden() throws Exception {
        UUID eventId = UUID.randomUUID(), owner = UUID.randomUUID(), other = UUID.randomUUID();
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext(
                "/api/v1/internal/events/" + eventId + "/ownership",
                exchange -> {
                    byte[] body =
                            ("{\"eventId\":\"" + eventId + "\",\"organizerId\":\"" + owner + "\"}")
                                    .getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().add("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, body.length);
                    exchange.getResponseBody().write(body);
                    exchange.close();
                });
        server.start();
        try {
            MockEnvironment env =
                    new MockEnvironment()
                            .withProperty(
                                    "prestigeplanner.order.event-service-url",
                                    "http://127.0.0.1:" + server.getAddress().getPort());
            OrderApplicationService service =
                    new OrderApplicationService(
                            mock(RegistrationRepository.class), mock(PaymentProvider.class), env);
            assertThatThrownBy(() -> service.eventRegistrations(eventId, other))
                    .isInstanceOf(ResponseStatusException.class)
                    .satisfies(
                            e -> {
                                ResponseStatusException x = (ResponseStatusException) e;
                                org.assertj.core.api.Assertions.assertThat(
                                                x.getStatusCode().value())
                                        .isEqualTo(403);
                            });
        } finally {
            server.stop(0);
        }
    }
}
