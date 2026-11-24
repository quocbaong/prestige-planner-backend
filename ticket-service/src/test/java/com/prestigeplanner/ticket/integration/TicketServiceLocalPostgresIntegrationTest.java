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
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.math.BigDecimal;
import java.util.UUID;

@EnabledIfSystemProperty(named = "postgres.integration", matches = "true")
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
class TicketServiceLocalPostgresIntegrationTest {
    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> required("ticket.url"));
        registry.add("spring.datasource.username", () -> required("ticket.username"));
        registry.add("spring.datasource.password", () -> required("ticket.password"));
        registry.add("spring.flyway.url", () -> required("ticket.url"));
        registry.add("spring.flyway.user", () -> required("ticket.username"));
        registry.add("spring.flyway.password", () -> required("ticket.password"));
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired TicketApplicationService service;

    @Test
    void repositoryRoundTripAgainstPostgres() {
        UUID eventId = UUID.randomUUID();
        TicketTypeResponse created =
                service.create(
                        eventId,
                        new CreateTicketTypeRequest(
                                "Integration",
                                "local postgres",
                                new BigDecimal("10.00"),
                                10,
                                2,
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
    }

    private static String required(String name) {
        String value = System.getProperty(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Missing -D" + name);
        }
        return value;
    }
}
