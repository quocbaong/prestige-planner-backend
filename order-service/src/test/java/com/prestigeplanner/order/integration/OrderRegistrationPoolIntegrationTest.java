package com.prestigeplanner.order.integration;

import static org.assertj.core.api.Assertions.assertThat;

import com.prestigeplanner.order.OrderServiceApplication;
import com.prestigeplanner.order.dto.request.RegisterEventRequest;
import com.prestigeplanner.order.dto.request.TicketSelectionRequest;
import com.prestigeplanner.order.service.OrderApplicationService;
import com.prestigeplanner.order.service.PaymentProvider;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * Several attendees booking at the same moment must not starve order-service's connection pool.
 *
 * <p>The k6 contend run (300 buyers, pool of 10) sold 7 of 100 free seats: register() held one
 * connection for the whole booking and then asked for a second one for the REQUIRES_NEW order
 * insert, so once every connection was held by a booking waiting for another, all of them waited
 * until Hikari gave up. Here the pool has 2 connections and 6 bookings start together; the event
 * snapshot is slow on purpose so they overlap the way real traffic does.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(
        classes = OrderServiceApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {
            "spring.autoconfigure.exclude=org.springframework.boot.autoconfigure.kafka.KafkaAutoConfiguration",
            "spring.flyway.enabled=true",
            "spring.jpa.hibernate.ddl-auto=validate",
            "prestigeplanner.order.persistence-enabled=true",
            "spring.datasource.hikari.maximum-pool-size=2",
            "spring.datasource.hikari.connection-timeout=2000"
        })
class OrderRegistrationPoolIntegrationTest {
    private static final UUID EVENT = UUID.randomUUID();
    private static final UUID TICKET_TYPE = UUID.randomUUID();
    private static final int BUYERS = 6;

    @Container
    static PostgreSQLContainer<?> postgres =
            new PostgreSQLContainer<>("postgres:16-alpine")
                    .withDatabaseName("order_db")
                    .withUsername("order_owner")
                    .withPassword("order_password");

    static final HttpServer peers = peers();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.flyway.url", postgres::getJdbcUrl);
        registry.add("spring.flyway.user", postgres::getUsername);
        registry.add("spring.flyway.password", postgres::getPassword);
        String peer = "http://localhost:" + peers.getAddress().getPort();
        registry.add("prestigeplanner.order.ticket-service-url", () -> peer);
        registry.add("prestigeplanner.order.event-service-url", () -> peer);
    }

    @Autowired OrderApplicationService orders;
    @Autowired JdbcTemplate jdbc;
    @MockBean KafkaTemplate<String, String> kafkaTemplate;
    @MockBean PaymentProvider payment;

    @AfterAll
    static void stopPeers() {
        peers.stop(0);
    }

    @Test
    void concurrentFreeBookingsAllConfirmWithAPoolSmallerThanTheCrowd() throws Exception {
        RegisterEventRequest request = RegisterEventRequest.builder()
                .tickets(List.of(new TicketSelectionRequest(TICKET_TYPE, 1)))
                .build();
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(BUYERS);
        List<Future<?>> bookings = new ArrayList<>();
        for (int i = 0; i < BUYERS; i++) {
            UUID attendee = UUID.randomUUID();
            Callable<Object> booking = () -> {
                start.await();
                return orders.register(EVENT, attendee, "Buyer", attendee + "@test.local", request);
            };
            bookings.add(pool.submit(booking));
        }
        start.countDown();

        List<String> failures = new ArrayList<>();
        for (Future<?> booking : bookings) {
            try {
                booking.get(60, TimeUnit.SECONDS);
            } catch (Exception failure) {
                Throwable root = failure;
                while (root.getCause() != null) root = root.getCause();
                failures.add(root.getClass().getSimpleName() + ": " + root.getMessage());
            }
        }
        pool.shutdownNow();

        assertThat(failures).isEmpty();
        assertThat(jdbc.queryForObject(
                        "SELECT count(*) FROM registrations WHERE event_id = ? AND status = 'CONFIRMED'",
                        Integer.class, EVENT))
                .isEqualTo(BUYERS);
    }

    /** One local server plays event-service and ticket-service for a free ticket type. */
    private static HttpServer peers() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            server.setExecutor(Executors.newCachedThreadPool());
            Instant start = Instant.now().plus(30, ChronoUnit.DAYS);
            server.createContext("/api/v1/internal/events/", exchange -> {
                pause(300);
                reply(exchange, """
                        {"eventId":"%s","organizerId":"%s","title":"Pool test","slug":"pool-test",
                         "status":"PUBLISHED","isSalesActive":true,"startDate":"%s","endDate":"%s",
                         "registrationDeadline":"%s","maxAttendees":100}
                        """.formatted(EVENT, UUID.randomUUID(), start, start.plus(3, ChronoUnit.HOURS),
                        start.minus(1, ChronoUnit.DAYS)));
            });
            server.createContext("/api/v1/internal/ticket-types/quote", exchange -> reply(exchange, """
                    {"eventId":"%s","totalAmount":0,"tickets":[{"ticketTypeId":"%s","name":"Free",
                     "price":0,"maxPerOrder":1,"availableQuantity":100,"active":true}]}
                    """.formatted(EVENT, TICKET_TYPE)));
            server.createContext("/api/v1/internal/tickets/fulfillment-state", exchange -> reply(exchange, """
                    {"itemsMatch":true,"qrComplete":true,"tickets":[{"id":"%s","ticketCode":"T-1",
                     "ticketTypeName":"Free","ticketPrice":0,"status":"ACTIVE"}]}
                    """.formatted(UUID.randomUUID())));
            server.createContext("/api/v1/internal/tickets/", exchange -> reply(exchange, "[]"));
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void pause(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void reply(HttpExchange exchange, String body) throws IOException {
        exchange.getRequestBody().readAllBytes();
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }
}
