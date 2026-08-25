package com.prestigeplanner.ticket.unit;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

import com.prestigeplanner.ticket.client.*;
import com.prestigeplanner.ticket.config.*;
import com.prestigeplanner.ticket.dto.request.*;
import com.prestigeplanner.ticket.dto.response.*;
import com.prestigeplanner.ticket.qr.*;
import com.prestigeplanner.ticket.repository.TicketRepository;
import com.prestigeplanner.ticket.service.*;
import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.web.server.ResponseStatusException;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

class TicketAuthorizationTest {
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
                                    "prestigeplanner.ticket.event-service-url",
                                    "http://127.0.0.1:" + server.getAddress().getPort());
            TicketApplicationService service =
                    new TicketApplicationService(
                            mock(TicketRepository.class),
                            env,
                            mock(TicketConfirmationService.class));
            assertThatThrownBy(() -> service.list(eventId, other))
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
