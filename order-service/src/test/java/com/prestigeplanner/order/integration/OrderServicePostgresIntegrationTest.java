package com.prestigeplanner.order.integration;

import static org.assertj.core.api.Assertions.assertThat;

import com.prestigeplanner.order.OrderServiceApplication;
import com.prestigeplanner.order.config.*;
import com.prestigeplanner.order.dto.request.*;
import com.prestigeplanner.order.dto.response.*;
import com.prestigeplanner.order.repository.RegistrationRepository;
import com.prestigeplanner.order.outbox.OrderOutboxClaimService;
import com.prestigeplanner.order.repository.OutboxEventRepository;
import com.prestigeplanner.order.service.*;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import com.prestigeplanner.order.service.PaymentProvider;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(
        classes = OrderServiceApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {
            "spring.autoconfigure.exclude=org.springframework.boot.autoconfigure.kafka.KafkaAutoConfiguration",
            "spring.flyway.enabled=true",
            "spring.jpa.hibernate.ddl-auto=validate",
            "prestigeplanner.order.persistence-enabled=true"
        })
class OrderServicePostgresIntegrationTest {
    @Container
    static PostgreSQLContainer<?> postgres =
            new PostgreSQLContainer<>("postgres:16-alpine")
                    .withDatabaseName("order_db")
                    .withUsername("order_owner")
                    .withPassword("order_password");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.flyway.url", postgres::getJdbcUrl);
        registry.add("spring.flyway.user", postgres::getUsername);
        registry.add("spring.flyway.password", postgres::getPassword);
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired RegistrationRepository store;
    @Autowired RefundAdminService refundAdmin;
    @Autowired OrderOutboxClaimService outboxClaims;
    @Autowired OutboxEventRepository outboxEvents;
    @MockBean KafkaTemplate<String, String> kafkaTemplate;
    // Resolving a refund now posts it in payment-service first; that peer is stubbed, not started.
    @MockBean PaymentProvider payment;

    @Test
    void flywayCreatesOnlyOrderOwnedSchemaFromEmptyDatabase() {
        Integer history =
                jdbc.queryForObject(
                        "select count(*) from flyway_schema_history where success = true",
                        Integer.class);
        List<String> tables =
                jdbc.queryForList(
                        """
                        select table_name from information_schema.tables
                        where table_schema = 'public'
                          and table_type = 'BASE TABLE'
                          and table_name <> 'flyway_schema_history'
                        order by table_name
                        """,
                        String.class);
        assertThat(history).isEqualTo(10);
        assertThat(tables)
                .containsExactly(
                        "inbox_event",
                        "order_idempotency",
                        "outbox_event",
                        "refund_requests",
                        "registration_items",
                        "registrations");
        assertThat(
                        jdbc.queryForObject(
                                """
                                select count(*) from information_schema.table_constraints
                                where constraint_type = 'FOREIGN KEY'
                                  and table_schema = 'public'
                                """,
                                Integer.class))
                .isEqualTo(3);
        assertThat(
                        jdbc.queryForObject(
                                """
                                select count(*) from information_schema.table_constraints
                                where table_schema = 'public'
                                  and table_name = 'registrations'
                                  and constraint_name = 'uq_registration_event_attendee'
                                """,
                                Integer.class))
                .isZero();
    }

    @Test
    void orderRepositoryRoundTripKeepsAmountsStatusAndExternalTicketReference() {
        UUID eventId = UUID.randomUUID();
        UUID attendeeId = UUID.randomUUID();
        UUID ticketTypeId = UUID.randomUUID();
        RegisterEventRequest request =
                new RegisterEventRequest(
                        List.of(new TicketSelectionRequest(ticketTypeId, 2)),
                        "EARLY",
                        "integration");

        TicketQuoteResponse quote =
                new TicketQuoteResponse(
                        eventId,
                        List.of(
                                new TicketQuoteLineResponse(
                                        ticketTypeId, "VIP", new BigDecimal("25.00"), 5, 10, true)),
                        new BigDecimal("50.00"));
        UUID registrationId =
                store.insert(
                        eventId,
                        attendeeId,
                        "Alice",
                        "alice@example.com",
                        request,
                        new BigDecimal("50.00"),
                        "PENDING",
                        quote);
        assertThat(store.registration(registrationId).get("status")).isEqualTo("PENDING");
        assertThat(store.items(registrationId))
                .containsExactly(new TicketSelectionRequest(ticketTypeId, 2));
        assertThat(
                        jdbc.queryForObject(
                                "select final_amount from registrations where id = ?",
                                BigDecimal.class,
                                registrationId))
                .isEqualByComparingTo("50.00");
        assertThat(
                        jdbc.queryForObject(
                                "select ticket_type_id from registration_items where"
                                        + " registration_id = ?",
                                UUID.class,
                                registrationId))
                .isEqualTo(ticketTypeId);
        assertThat(
                        jdbc.queryForObject(
                                "select unit_price from registration_items where registration_id ="
                                        + " ?",
                                BigDecimal.class,
                                registrationId))
                .isEqualByComparingTo("25.00");
        assertThat(
                        jdbc.queryForObject(
                                "select attendee_name from registrations where id = ?",
                                String.class,
                                registrationId))
                .isEqualTo("Alice");
        assertThat(
                        jdbc.queryForObject(
                                "select attendee_email from registrations where id = ?",
                                String.class,
                                registrationId))
                .isEqualTo("alice@example.com");

        OrderMetricsResponse pending = store.metrics(eventId);
        assertThat(pending.getRegistrationCount()).isEqualTo(1);
        assertThat(pending.getPendingCount()).isEqualTo(1);
        assertThat(pending.getTicketQuantity()).isZero();
        assertThat(pending.getCompletedAmount()).isEqualByComparingTo("0.00");
        assertThat(store.reportRegistrations(eventId)).hasSize(1);
        assertThat(store.reportItems(eventId)).isEmpty();

        store.confirm(registrationId);
        OrderMetricsResponse confirmed = store.metrics(eventId);
        assertThat(confirmed.getConfirmedCount()).isEqualTo(1);
        assertThat(confirmed.getTicketQuantity()).isEqualTo(2);
        assertThat(confirmed.getCompletedAmount()).isEqualByComparingTo("50.00");
        assertThat(confirmed.getAverageOrderValue()).isEqualByComparingTo("50.00");
        assertThat(store.reportItems(eventId).get(0).getUnitPrice()).isEqualByComparingTo("25.00");
    }

    @Test
    void refundRequiredIsRecordedOnceForALatePayment() {
        UUID eventId = UUID.randomUUID();
        UUID attendeeId = UUID.randomUUID();
        RegisterEventRequest request = new RegisterEventRequest(
                List.of(new TicketSelectionRequest(UUID.randomUUID(), 1)), null, "late-payment");
        UUID registrationId = store.insert(
                eventId, attendeeId, request, new BigDecimal("50.00"), "PENDING");

        store.refundRequired(registrationId, new BigDecimal("50.00"), "late payment");
        store.refundRequired(registrationId, new BigDecimal("50.00"), "late payment");

        assertThat(jdbc.queryForObject(
                        "select count(*) from refund_requests where registration_id = ?",
                        Integer.class, registrationId))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject(
                        "select amount from refund_requests where registration_id = ?",
                        BigDecimal.class, registrationId))
                .isEqualByComparingTo("50.00");
        assertThat(jdbc.queryForObject(
                        "select status from refund_requests where registration_id = ?",
                        String.class, registrationId))
                .isEqualTo("REQUIRED");
    }

    @Test
    void adminQueueListsAndResolvesARefundRequest() {
        UUID eventId = UUID.randomUUID();
        UUID attendeeId = UUID.randomUUID();
        RegisterEventRequest request = new RegisterEventRequest(
                List.of(new TicketSelectionRequest(UUID.randomUUID(), 1)), null, "refund-queue");
        UUID registrationId = store.insert(
                eventId, attendeeId, "Alice", "alice@example.com", request,
                new BigDecimal("50.00"), "CANCELLED", null);
        store.refundRequired(registrationId, new BigDecimal("50.00"), "late payment");

        RefundRequestResponse row = refundAdmin.queue("REQUIRED").stream()
                .filter(candidate -> registrationId.equals(candidate.getRegistrationId()))
                .findFirst()
                .orElseThrow();
        assertThat(row.getEventId()).isEqualTo(eventId);
        assertThat(row.getAttendeeEmail()).isEqualTo("alice@example.com");
        assertThat(row.getRegistrationStatus()).isEqualTo("CANCELLED");
        assertThat(row.getStatus()).isEqualTo("REQUIRED");
        assertThat(row.getAmount()).isEqualByComparingTo("50.00");

        UUID adminId = UUID.randomUUID();
        org.mockito.Mockito.when(payment.refund(registrationId, adminId, "bank reference 123")).thenReturn("REFUNDED");
        RefundRequestResponse resolved = refundAdmin.resolve(row.getId(), adminId, "bank reference 123");

        assertThat(resolved.getStatus()).isEqualTo("RESOLVED");
        assertThat(resolved.getResolvedBy()).isEqualTo(adminId);
        assertThat(resolved.getResolutionNote()).isEqualTo("bank reference 123");
        assertThat(resolved.getResolvedAt()).isNotNull();
        assertThat(refundAdmin.queue("REQUIRED"))
                .noneMatch(candidate -> row.getId().equals(candidate.getId()));
        assertThat(jdbc.queryForObject(
                        "select status from refund_requests where id = ?", String.class, row.getId()))
                .isEqualTo("RESOLVED");
        assertThat(jdbc.queryForObject(
                        "select resolved_by from refund_requests where id = ?", UUID.class, row.getId()))
                .isEqualTo(adminId);
        assertThat(resolved.getRegistrationStatus()).isEqualTo("REFUNDED");
        assertThat(store.findByEventIdAndStatusIn(eventId, List.of("REFUNDED")))
                .extracting(r -> r.getId()).containsExactly(registrationId);
    }

    @Test
    void idempotencyClaimAndOutboxUseJpaPersistenceBoundary() {
        UUID eventId = UUID.randomUUID();
        UUID attendeeId = UUID.randomUUID();
        UUID ticketTypeId = UUID.randomUUID();
        RegisterEventRequest request = new RegisterEventRequest(
                List.of(new TicketSelectionRequest(ticketTypeId, 1)), null, "idempotent");
        UUID registrationId = store.insertWithIdempotency(
                eventId, attendeeId, "Alice", "alice@example.com", request,
                new BigDecimal("10.00"), null, "idem-1", "hash-1");

        assertThat(store.idempotency(attendeeId, "idem-1").orElseThrow().get("registration_id"))
                .isEqualTo(registrationId);
        UUID outboxId = UUID.randomUUID();
        store.outbox(
                outboxId,
                registrationId,
                "registration.confirmed",
                java.util.Map.of("registrationId", registrationId.toString()),
                "corr-1",
                "prestige-planner.order.events.v1");

        assertThat(outboxClaims.claimBatch(10, 10, "test-claim"))
                .extracting(event -> event.getEventId())
                .contains(outboxId);
        assertThat(outboxClaims.claimBatch(10, 10, "other-claim"))
                .noneMatch(event -> event.getEventId().equals(outboxId));

        outboxEvents.markFailed(
                outboxId, "test-claim", "broker unavailable", java.time.OffsetDateTime.now().minusSeconds(1));
        assertThat(outboxClaims.claimBatch(10, 10, "retry-claim"))
                .extracting(event -> event.getEventId())
                .contains(outboxId);
    }

    @Test
    void sameAttendeeCanCreateMultipleRegistrationsForOneEvent() {
        UUID eventId = UUID.randomUUID();
        UUID attendeeId = UUID.randomUUID();
        RegisterEventRequest request = new RegisterEventRequest(
                List.of(new TicketSelectionRequest(UUID.randomUUID(), 1)), null, "multiple-orders");
        UUID firstRegistrationId =
                store.insert(eventId, attendeeId, request, new BigDecimal("10.00"), "PENDING");

        UUID secondRegistrationId =
                store.insertWithIdempotency(
                        eventId,
                        attendeeId,
                        "Alice",
                        "alice@example.com",
                        request,
                        new BigDecimal("10.00"),
                        null,
                        "multiple-orders-key",
                        "multiple-orders-hash");

        assertThat(secondRegistrationId).isNotEqualTo(firstRegistrationId);
        assertThat(
                        jdbc.queryForObject(
                                "select count(*) from registrations where event_id = ? and attendee_id = ?",
                                Integer.class,
                                eventId,
                                attendeeId))
                .isEqualTo(2);
        assertThat(
                        store.idempotency(attendeeId, "multiple-orders-key")
                                .orElseThrow()
                                .get("registration_id"))
                .isEqualTo(secondRegistrationId);
    }
}
