package com.prestigeplanner.order.integration;

import static org.assertj.core.api.Assertions.assertThat;

import com.prestigeplanner.order.OrderServiceApplication;
import com.prestigeplanner.order.config.*;
import com.prestigeplanner.order.dto.request.*;
import com.prestigeplanner.order.dto.response.*;
import com.prestigeplanner.order.repository.RegistrationRepository;
import com.prestigeplanner.order.service.*;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

@EnabledIfSystemProperty(named = "postgres.integration", matches = "true")
@SpringBootTest(
        classes = OrderServiceApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {
            "spring.autoconfigure.exclude=org.springframework.boot.autoconfigure.kafka.KafkaAutoConfiguration",
            "spring.flyway.enabled=true",
            "spring.jpa.hibernate.ddl-auto=validate",
            "prestigeplanner.order.persistence-enabled=true"
        })
class OrderServiceLocalPostgresIntegrationTest {
    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> required("order.url"));
        registry.add("spring.datasource.username", () -> required("order.username"));
        registry.add("spring.datasource.password", () -> required("order.password"));
        registry.add("spring.flyway.url", () -> required("order.url"));
        registry.add("spring.flyway.user", () -> required("order.username"));
        registry.add("spring.flyway.password", () -> required("order.password"));
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired RegistrationRepository store;
    @Autowired RefundAdminService refundAdmin;
    @org.springframework.boot.test.mock.mockito.MockBean
    org.springframework.kafka.core.KafkaTemplate<String, String> kafkaTemplate;
    @Autowired org.springframework.transaction.PlatformTransactionManager transactionManager;

    @Test
    void checkoutIdentitySurvivesDownstreamTransactionRollback() {
        UUID event = UUID.randomUUID(), attendee = UUID.randomUUID(), type = UUID.randomUUID();
        String key = UUID.randomUUID().toString();
        var request = new RegisterEventRequest(List.of(new TicketSelectionRequest(type, 1)), null, null);
        UUID id = new org.springframework.transaction.support.TransactionTemplate(transactionManager).execute(status -> {
            UUID created = store.insertWithIdempotency(event, attendee, "Holder", "holder@example.test", request,
                    BigDecimal.TEN, null, key, "a".repeat(64));
            status.setRollbackOnly(); // e.g. Ticket or Payment HTTP failure after order creation
            return created;
        });
        assertThat(store.registration(id).get("status")).isEqualTo("PENDING");
        assertThat(store.items(id)).containsExactly(new TicketSelectionRequest(type, 1));
        assertThat(store.idempotency(attendee, key)).isPresent();
        assertThat(store.idempotency(attendee, key).orElseThrow().get("registration_id")).isEqualTo(id);
    }

    @Test
    void repositoryRoundTripAgainstPostgres() {
        UUID eventId = UUID.randomUUID();
        UUID attendeeId = UUID.randomUUID();
        UUID ticketTypeId = UUID.randomUUID();
        RegisterEventRequest request =
                new RegisterEventRequest(
                        List.of(new TicketSelectionRequest(ticketTypeId, 2)),
                        null,
                        "local postgres");
        UUID id = store.insert(eventId, attendeeId, request, new BigDecimal("20.00"), "PENDING");
        assertThat(store.items(id)).containsExactly(new TicketSelectionRequest(ticketTypeId, 2));
        assertThat(
                        jdbc.queryForObject(
                                "select event_id from registrations where id = ?", UUID.class, id))
                .isEqualTo(eventId);
    }

    @Test
    void refundQueueAndResolutionRoundTripAgainstPostgres() {
        UUID eventId = UUID.randomUUID();
        UUID attendeeId = UUID.randomUUID();
        var request = new RegisterEventRequest(
                List.of(new TicketSelectionRequest(UUID.randomUUID(), 1)), null, "local refund queue");
        UUID registrationId = store.insert(eventId, attendeeId, "Alice", "alice@example.test",
                request, new BigDecimal("50.00"), "CANCELLED", null);
        store.refundRequired(registrationId, new BigDecimal("50.00"), "late payment");

        RefundRequestResponse row = refundAdmin.queue("REQUIRED").stream()
                .filter(candidate -> registrationId.equals(candidate.getRegistrationId()))
                .findFirst()
                .orElseThrow();
        assertThat(row.getEventId()).isEqualTo(eventId);
        assertThat(row.getRegistrationStatus()).isEqualTo("CANCELLED");

        UUID adminId = UUID.randomUUID();
        RefundRequestResponse resolved = refundAdmin.resolve(row.getId(), adminId, "local bank ref");

        assertThat(resolved.getStatus()).isEqualTo("RESOLVED");
        assertThat(resolved.getResolvedBy()).isEqualTo(adminId);
        assertThat(resolved.getResolutionNote()).isEqualTo("local bank ref");
        assertThat(refundAdmin.queue("REQUIRED"))
                .noneMatch(candidate -> row.getId().equals(candidate.getId()));
    }

    @Test
    void confirmationRefreshesAnAlreadyLoadedOrderWithinTheSameTransaction() {
        assertStatusTransitionIsVisible(true);
    }

    @Test
    void cancellationRefreshesAnAlreadyLoadedOrderWithinTheSameTransaction() {
        assertStatusTransitionIsVisible(false);
    }

    private void assertStatusTransitionIsVisible(boolean confirm) {
        new org.springframework.transaction.support.TransactionTemplate(transactionManager)
                .executeWithoutResult(transaction -> {
                    try {
                        var request = new RegisterEventRequest(
                                List.of(new TicketSelectionRequest(UUID.randomUUID(), 1)), null, null);
                        UUID id = store.insert(UUID.randomUUID(), UUID.randomUUID(), request,
                                BigDecimal.TEN, "PENDING");
                        // Reproduce checkout: load PENDING into the first-level cache before updating.
                        assertThat(store.registration(id).get("status")).isEqualTo("PENDING");
                        // Clearing the cache must not discard other unflushed changes.
                        store.findById(id).orElseThrow().setNotes("preserve pending changes");

                        assertThat(confirm ? store.confirm(id) : store.cancel(id)).isEqualTo(1);
                        var updated = store.registration(id);
                        assertThat(updated.get("status")).isEqualTo(confirm ? "CONFIRMED" : "CANCELLED");
                        assertThat(updated.get(confirm ? "confirmed_at" : "cancelled_at")).isNotNull();
                        assertThat(updated.get("notes")).isEqualTo("preserve pending changes");
                        assertThat(confirm ? store.confirm(id) : store.cancel(id)).isZero();
                    } finally {
                        transaction.setRollbackOnly();
                    }
                });
    }

    private static String required(String name) {
        String value = System.getProperty(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Missing -D" + name);
        }
        return value;
    }
}
