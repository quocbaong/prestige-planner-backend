package com.prestigeplanner.ticket.unit;

import static org.assertj.core.api.Assertions.assertThat;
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
import java.util.List;
import java.util.Map;
import java.util.UUID;

class TicketAuthorizationTest {
    @Test
    void reportForAnotherOrganizersEventIsForbidden() throws Exception {
        UUID eventId = UUID.randomUUID(), owner = UUID.randomUUID(), other = UUID.randomUUID();
        TicketRepository store = mock(TicketRepository.class);
        HttpServer server = ownershipStub(eventId, owner, "DRAFT");
        try {
            assertThatThrownBy(() -> servicePointingAt(server, store).report(eventId, other))
                    .isInstanceOf(ResponseStatusException.class)
                    .satisfies(e -> assertThat(((ResponseStatusException) e).getStatusCode().value()).isEqualTo(403));
            verifyNoInteractions(store);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void organizerWhoDoesNotOwnEventIsForbidden() throws Exception {
        UUID eventId = UUID.randomUUID(), owner = UUID.randomUUID(), other = UUID.randomUUID();
        HttpServer server = ownershipStub(eventId, owner, "DRAFT");
        try {
            TicketApplicationService service =
                    servicePointingAt(server, mock(TicketRepository.class));
            assertThatThrownBy(() -> service.list(eventId, other))
                    .isInstanceOf(ResponseStatusException.class)
                    .satisfies(
                            e ->
                                    assertThat(((ResponseStatusException) e).getStatusCode().value())
                                            .isEqualTo(403));
        } finally {
            server.stop(0);
        }
    }

    /**
     * The ownership probe also carries the event's status, and this guard reads it: an event that is
     * already on sale must keep at least one ticket type. Every public read and the organizer's own
     * list label an event with none as "free", while in fact nothing is on sale at all.
     */
    @Test
    void ownerMayNotDeleteTheLastTicketTypeOfAPublishedEvent() throws Exception {
        UUID eventId = UUID.randomUUID(), owner = UUID.randomUUID(), typeId = UUID.randomUUID();
        TicketRepository store = mock(TicketRepository.class);
        when(store.types(eventId)).thenReturn(List.of(Map.of()));
        when(store.type(typeId)).thenReturn(Map.of("event_id", eventId));
        HttpServer server = ownershipStub(eventId, owner, "PUBLISHED");
        try {
            TicketApplicationService service = servicePointingAt(server, store);
            assertThatThrownBy(() -> service.delete(eventId, owner, typeId))
                    .isInstanceOf(ResponseStatusException.class)
                    .satisfies(
                            e ->
                                    assertThat(((ResponseStatusException) e).getStatusCode().value())
                                            .isEqualTo(409));
            // The refusal is the whole call: the row survives.
            verify(store, never()).deleteType(any());
        } finally {
            server.stop(0);
        }
    }

    /** The guard counts types, it does not blanket-ban deletes on a published event. */
    @Test
    void ownerMayStillDeleteOneOfSeveralTicketTypesOnAPublishedEvent() throws Exception {
        UUID eventId = UUID.randomUUID(), owner = UUID.randomUUID(), typeId = UUID.randomUUID();
        TicketRepository store = mock(TicketRepository.class);
        when(store.types(eventId)).thenReturn(List.of(Map.of(), Map.of()));
        when(store.type(typeId)).thenReturn(Map.of("event_id", eventId));
        HttpServer server = ownershipStub(eventId, owner, "PUBLISHED");
        try {
            servicePointingAt(server, store).delete(eventId, owner, typeId);
            verify(store).deleteType(typeId);
        } finally {
            server.stop(0);
        }
    }

    /** Nothing is on sale yet, so the organizer is free to rework the catalogue. */
    @Test
    void ownerMayDeleteTheLastTicketTypeOfAnUnpublishedEvent() throws Exception {
        UUID eventId = UUID.randomUUID(), owner = UUID.randomUUID(), typeId = UUID.randomUUID();
        TicketRepository store = mock(TicketRepository.class);
        when(store.types(eventId)).thenReturn(List.of(Map.of()));
        when(store.type(typeId)).thenReturn(Map.of("event_id", eventId));
        HttpServer server = ownershipStub(eventId, owner, "DRAFT");
        try {
            servicePointingAt(server, store).delete(eventId, owner, typeId);
            verify(store).deleteType(typeId);
        } finally {
            server.stop(0);
        }
    }

    /** A real event-service stand-in, because the probe's answer is what the guards read. */
    private static HttpServer ownershipStub(UUID eventId, UUID owner, String status)
            throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext(
                "/api/v1/internal/events/" + eventId + "/ownership",
                exchange -> {
                    byte[] body =
                            ("{\"eventId\":\""
                                            + eventId
                                            + "\",\"organizerId\":\""
                                            + owner
                                            + "\",\"status\":\""
                                            + status
                                            + "\"}")
                                    .getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().add("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, body.length);
                    exchange.getResponseBody().write(body);
                    exchange.close();
                });
        server.start();
        return server;
    }

    private static TicketApplicationService servicePointingAt(
            HttpServer server, TicketRepository store) {
        return new TicketApplicationService(
                store,
                new MockEnvironment()
                        .withProperty(
                                "prestigeplanner.ticket.event-service-url",
                                "http://127.0.0.1:" + server.getAddress().getPort()),
                mock(TicketConfirmationService.class), mock(com.prestigeplanner.ticket.qr.DynamicQrCodec.class));
    }
}
