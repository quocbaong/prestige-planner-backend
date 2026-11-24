package com.prestigeplanner.ticket.integration;

import com.prestigeplanner.ticket.qr.DynamicQrCodec;
import com.prestigeplanner.ticket.repository.TicketRepository;
import com.prestigeplanner.ticket.service.TicketApplicationService;
import com.prestigeplanner.ticket.service.TicketConfirmationService;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;
import org.springframework.mock.env.MockEnvironment;

final class CheckInTestOwner implements AutoCloseable {
    private final HttpServer server;
    final TicketApplicationService service;
    CheckInTestOwner(UUID organizer, TicketRepository store, TicketConfirmationService confirmation, DynamicQrCodec codec) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            byte[] body = ("{\"organizerId\":\"" + organizer + "\",\"status\":\"PUBLISHED\",\"isOnline\":false,\"startDate\":\"" + Instant.now() + "\"}").getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        service = new TicketApplicationService(store, new MockEnvironment().withProperty("prestigeplanner.ticket.event-service-url", "http://127.0.0.1:" + server.getAddress().getPort()), confirmation, codec);
    }
    public void close() { server.stop(0); }
}
