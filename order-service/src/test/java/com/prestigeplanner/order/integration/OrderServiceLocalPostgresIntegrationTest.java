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

@EnabledIfSystemProperty(named = "phase6.postgres.integration", matches = "true")
@SpringBootTest(
        classes = OrderServiceApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {
            "spring.autoconfigure.exclude=org.springframework.boot.autoconfigure.kafka.KafkaAutoConfiguration",
            "spring.flyway.enabled=true",
            "spring.jpa.hibernate.ddl-auto=validate",
            "prestigeplanner.order.persistence-enabled=true",
            "prestigeplanner.sample-flow.enabled=false"
        })
class OrderServiceLocalPostgresIntegrationTest {
    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> required("phase6.order.url"));
        registry.add("spring.datasource.username", () -> required("phase6.order.username"));
        registry.add("spring.datasource.password", () -> required("phase6.order.password"));
        registry.add("spring.flyway.url", () -> required("phase6.order.url"));
        registry.add("spring.flyway.user", () -> required("phase6.order.username"));
        registry.add("spring.flyway.password", () -> required("phase6.order.password"));
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired RegistrationRepository store;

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

    private static String required(String name) {
        String value = System.getProperty(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Missing -D" + name);
        }
        return value;
    }
}
