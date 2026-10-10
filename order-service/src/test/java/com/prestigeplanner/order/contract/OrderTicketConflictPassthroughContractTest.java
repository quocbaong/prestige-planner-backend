package com.prestigeplanner.order.contract;

import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.prestigeplanner.order.dto.request.RegisterEventRequest;
import com.prestigeplanner.order.dto.request.TicketSelectionRequest;
import com.prestigeplanner.order.dto.response.RegistrationDetailResponse;
import com.prestigeplanner.order.exception.OrderExceptionHandler;
import com.prestigeplanner.order.repository.RegistrationRepository;
import com.prestigeplanner.order.service.OrderApplicationService;
import com.prestigeplanner.order.service.PaymentProvider;
import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

/**
 * Pins the consumer half of the ticket-service/order-service error contract.
 *
 * <p>The JSON body built here is exactly what ticket-service's {@code TicketExceptionHandler}
 * emits for a {@code TicketConflictException} — the mirror of
 * {@code TicketConflictCodeContractTest} on the ticket-service side. order-service must
 * re-emit that code unchanged instead of collapsing it to a hardcoded
 * {@code FULFILLMENT_CAPACITY_CONFLICT}, or the frontend cannot tell the user which limit
 * they hit.
 *
 * <p>There is no shared constants module between the two services, so the code strings are
 * duplicated here on purpose: the duplication is the seam, and these two tests are what
 * catch it drifting.
 */
class OrderTicketConflictPassthroughContractTest {
    private static final String QUOTE_PATH = "/api/v1/internal/ticket-types/quote";

    private final UUID eventId = UUID.randomUUID();
    private final UUID attendeeId = UUID.randomUUID();
    private final UUID organizerId = UUID.randomUUID();
    private final UUID ticketTypeId = UUID.randomUUID();

    @ParameterizedTest
    @ValueSource(
            strings = {
                "TICKETS_UNAVAILABLE",
                "MAX_PER_ORDER_EXCEEDED",
                "TICKETS_NOT_ON_SALE",
                "ATTENDEE_LIMIT_EXCEEDED",
                "FULFILLMENT_CAPACITY_CONFLICT",
                "TICKET_ISSUANCE_PAYLOAD_MISMATCH"
            })
    void ticketServiceConflictCodeIsReEmittedToTheCaller(String code) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        json(server, "/api/v1/internal/events/" + eventId + "/ownership", 200, ownershipBody());
        json(
                server,
                QUOTE_PATH,
                409,
                """
                {"code":"%s","message":"Not enough tickets available",
                 "correlationId":"corr-1","details":[]}
                """
                        .formatted(code));
        server.start();
        try {
            MockMvc mvc = mvcFor(server);

            mvc.perform(get("/register"))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value(code));
        } finally {
            server.stop(0);
        }
    }

    /**
     * A downstream 4xx that is not a conflict keeps its own status *and* its own code.
     *
     * <p>{@code quote} also fails with 404 ({@code TicketRepositoryCustomImpl:348}, the ticket
     * type was deleted between page load and submit) and 400 ({@code :349}, the type does not
     * belong to the event). Reporting those as 502 would tell the attendee the ticket service
     * is down when the real fault is their own selection; dropping the code would leave them
     * with order-service's generic one. Spec §4.4 requires both the code and the status.
     */
    @ParameterizedTest
    @ValueSource(ints = {400, 404})
    void nonConflictDownstreamStatusIsNotRelabelledAsBadGateway(int downstreamStatus)
            throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        json(server, "/api/v1/internal/events/" + eventId + "/ownership", 200, ownershipBody());
        json(
                server,
                QUOTE_PATH,
                downstreamStatus,
                """
                {"code":"TICKET_TYPE_NOT_FOUND","message":"Ticket type not found",
                 "correlationId":"corr-1","details":[]}
                """);
        server.start();
        try {
            mvcFor(server)
                    .perform(get("/register"))
                    .andExpect(status().is(downstreamStatus))
                    .andExpect(jsonPath("$.code").value("TICKET_TYPE_NOT_FOUND"));
        } finally {
            server.stop(0);
        }
    }

    private MockMvc mvcFor(HttpServer server) {
        String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
        MockEnvironment env =
                new MockEnvironment()
                        .withProperty("prestigeplanner.order.ticket-service-url", baseUrl)
                        .withProperty("prestigeplanner.order.event-service-url", baseUrl);
        OrderApplicationService service =
                new OrderApplicationService(
                        mock(RegistrationRepository.class), mock(PaymentProvider.class), env);
        return MockMvcBuilders.standaloneSetup(
                        new RegisterController(
                                service,
                                eventId,
                                attendeeId,
                                new RegisterEventRequest(
                                        List.of(new TicketSelectionRequest(ticketTypeId, 2)),
                                        null,
                                        null)))
                .setControllerAdvice(new OrderExceptionHandler())
                .build();
    }

    private String ownershipBody() {
        return """
               {"eventId":"%s","organizerId":"%s","title":"Launch event","slug":"launch-event",
                "status":"PUBLISHED","isSalesActive":true,"startDate":"2030-01-01T00:00:00Z",
                "maxAttendees":100}
               """
                .formatted(eventId, organizerId);
    }

    private static void json(HttpServer server, String path, int status, String body) {
        server.createContext(
                path,
                exchange -> {
                    byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().add("Content-Type", "application/json");
                    exchange.sendResponseHeaders(status, bytes.length);
                    exchange.getResponseBody().write(bytes);
                    exchange.close();
                });
    }

    @RestController
    static class RegisterController {
        private final OrderApplicationService service;
        private final UUID eventId;
        private final UUID attendeeId;
        private final RegisterEventRequest request;

        RegisterController(
                OrderApplicationService service,
                UUID eventId,
                UUID attendeeId,
                RegisterEventRequest request) {
            this.service = service;
            this.eventId = eventId;
            this.attendeeId = attendeeId;
            this.request = request;
        }

        @GetMapping("/register")
        RegistrationDetailResponse register() {
            return service.register(eventId, attendeeId, "Alice", "alice@example.com", request);
        }
    }
}
