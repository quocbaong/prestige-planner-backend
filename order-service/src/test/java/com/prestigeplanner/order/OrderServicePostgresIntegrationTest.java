package com.prestigeplanner.order;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(classes = OrderServiceApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {
                "spring.autoconfigure.exclude=org.springframework.boot.autoconfigure.kafka.KafkaAutoConfiguration",
                "spring.flyway.enabled=true",
                "prestigeplanner.order.persistence-enabled=true",
                "prestigeplanner.sample-flow.enabled=false"
        })
class OrderServicePostgresIntegrationTest {
    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine")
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
    @Autowired OrderStore store;

    @Test
    void flywayCreatesOnlyOrderOwnedSchemaFromEmptyDatabase() {
        Integer history = jdbc.queryForObject(
                "select count(*) from flyway_schema_history where success = true", Integer.class);
        Integer tables = jdbc.queryForObject("""
                select count(*) from information_schema.tables
                where table_schema = 'public'
                  and table_name in ('registrations','registration_items',
                                     'migration_checkpoint','phase6_id_mapping')
                """, Integer.class);
        assertThat(history).isEqualTo(4);
        assertThat(tables).isEqualTo(4);
        assertThat(jdbc.queryForObject("""
                select count(*) from information_schema.table_constraints
                where constraint_type = 'FOREIGN KEY'
                  and table_schema = 'public'
                """, Integer.class)).isEqualTo(2);
    }

    @Test
    void orderRepositoryRoundTripKeepsAmountsStatusAndExternalTicketReference() {
        UUID eventId = UUID.randomUUID();
        UUID attendeeId = UUID.randomUUID();
        UUID ticketTypeId = UUID.randomUUID();
        RegisterEventRequest request = new RegisterEventRequest(
                List.of(new TicketSelection(ticketTypeId, 2)), "EARLY", "integration");

        TicketQuoteResponse quote = new TicketQuoteResponse(eventId,
                List.of(new TicketQuoteLine(ticketTypeId, "VIP", new BigDecimal("25.00"), 5, 10, true)),
                new BigDecimal("50.00"));
        UUID registrationId = store.insert(eventId, attendeeId, "Alice", "alice@example.com", request,
                new BigDecimal("50.00"), "PENDING", quote);
        assertThat(store.registration(registrationId).get("status")).isEqualTo("PENDING");
        assertThat(store.items(registrationId))
                .containsExactly(new TicketSelection(ticketTypeId, 2));
        assertThat(jdbc.queryForObject(
                "select final_amount from registrations where id = ?",
                BigDecimal.class, registrationId)).isEqualByComparingTo("50.00");
        assertThat(jdbc.queryForObject(
                "select ticket_type_id from registration_items where registration_id = ?",
                UUID.class, registrationId)).isEqualTo(ticketTypeId);
        assertThat(jdbc.queryForObject(
                "select unit_price from registration_items where registration_id = ?",
                BigDecimal.class, registrationId)).isEqualByComparingTo("25.00");
        assertThat(jdbc.queryForObject(
                "select attendee_name from registrations where id = ?",
                String.class, registrationId)).isEqualTo("Alice");
        assertThat(jdbc.queryForObject(
                "select attendee_email from registrations where id = ?",
                String.class, registrationId)).isEqualTo("alice@example.com");

        OrderMetricsResponse pending = store.metrics(eventId);
        assertThat(pending.registrationCount()).isEqualTo(1);
        assertThat(pending.pendingCount()).isEqualTo(1);
        assertThat(pending.ticketQuantity()).isEqualTo(2);
        assertThat(pending.completedAmount()).isEqualByComparingTo("0.00");
        assertThat(store.reportRegistrations(eventId)).hasSize(1);
        assertThat(store.reportItems(eventId).get(0).unitPrice()).isEqualByComparingTo("25.00");

        store.confirm(registrationId);
        OrderMetricsResponse confirmed = store.metrics(eventId);
        assertThat(confirmed.confirmedCount()).isEqualTo(1);
        assertThat(confirmed.completedAmount()).isEqualByComparingTo("50.00");
        assertThat(confirmed.averageOrderValue()).isEqualByComparingTo("50.00");
    }
}
