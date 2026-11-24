package com.prestigeplanner.ticket.integration;

import static org.assertj.core.api.Assertions.assertThat;

import com.prestigeplanner.ticket.TicketServiceApplication;
import com.prestigeplanner.ticket.client.*;
import com.prestigeplanner.ticket.config.*;
import com.prestigeplanner.ticket.dto.request.*;
import com.prestigeplanner.ticket.dto.response.*;
import com.prestigeplanner.ticket.qr.*;
import com.prestigeplanner.ticket.service.*;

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
import java.util.UUID;

@Testcontainers(disabledWithoutDocker = true)
@org.springframework.test.context.TestPropertySource(properties = "prestigeplanner.ticket.qr.secret=test-only-qr-secret-at-least-32-characters")
@SpringBootTest(
        classes = TicketServiceApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {
            "spring.autoconfigure.exclude=",
            "spring.flyway.enabled=true",
            "spring.jpa.hibernate.ddl-auto=validate",
            "prestigeplanner.ticket.persistence-enabled=true"
        })
class TicketServicePostgresIntegrationTest {
    @Container
    static PostgreSQLContainer<?> postgres =
            new PostgreSQLContainer<>("postgres:16-alpine")
                    .withDatabaseName("ticket_db")
                    .withUsername("ticket_owner")
                    .withPassword("ticket_password");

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
    @Autowired TicketApplicationService service;

    @Test
    void flywayCreatesOnlyTicketOwnedSchemaFromEmptyDatabase() {
        Integer history =
                jdbc.queryForObject(
                        "select count(*) from flyway_schema_history where success = true",
                        Integer.class);
        Integer tables =
                jdbc.queryForObject(
                        """
select count(*) from information_schema.tables
where table_schema = 'public'
  and table_name in ('ticket_types','tickets','qr_codes',
                     'ticket_issuance')
""",
                        Integer.class);
        assertThat(history).isEqualTo(6);
        assertThat(tables).isEqualTo(4);
        assertThat(
                        jdbc.queryForObject(
                                """
                                select count(*) from information_schema.table_constraints
                                where constraint_type = 'FOREIGN KEY'
                                  and table_schema = 'public'
                                  and constraint_name not like 'flyway%'
                                """,
                                Integer.class))
                .isEqualTo(2);
    }

    @Test
    void ticketRepositoryRoundTripPreservesExternalReferencesWithoutCrossDatabaseFk() {
        UUID eventId = UUID.randomUUID();
        TicketTypeResponse created =
                service.create(
                        eventId,
                        new CreateTicketTypeRequest(
                                "Standard",
                                "integration",
                                new BigDecimal("25.00"),
                                20,
                                5,
                                null,
                                null));

        assertThat(service.list(eventId))
                .extracting(TicketTypeResponse::getId)
                .contains(created.getId());
        assertThat(
                        jdbc.queryForObject(
                                "select event_id from ticket_types where id = ?",
                                UUID.class,
                                created.getId()))
                .isEqualTo(eventId);
        assertThat(
                        jdbc.queryForObject(
                                "select count(*) from tickets where ticket_type_id = ?",
                                Integer.class,
                                created.getId()))
                .isZero();

        TicketMetricResponse metrics = service.metrics(eventId);
        assertThat(metrics.getTotalCapacity()).isEqualTo(20);
        assertThat(metrics.getAvailableTickets()).isEqualTo(20);
        assertThat(metrics.getTicketTypeCount()).isEqualTo(1);
        assertThat(metrics.getQrIssuedTickets()).isZero();
        assertThat(service.report(eventId).getTickets()).isEmpty();
    }
}
