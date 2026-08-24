package com.prestigeplanner.order;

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

import static org.assertj.core.api.Assertions.assertThat;

@EnabledIfSystemProperty(named = "phase6.postgres.integration", matches = "true")
@SpringBootTest(classes = OrderServiceApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {
                "spring.autoconfigure.exclude=org.springframework.boot.autoconfigure.kafka.KafkaAutoConfiguration",
                "spring.flyway.enabled=true",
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
    @Autowired OrderStore store;

    @Test
    void repositoryRoundTripAgainstPostgres() {
        UUID eventId = UUID.randomUUID();
        UUID attendeeId = UUID.randomUUID();
        UUID ticketTypeId = UUID.randomUUID();
        RegisterEventRequest request = new RegisterEventRequest(
                List.of(new TicketSelection(ticketTypeId, 2)), null, "local postgres");
        UUID id = store.insert(eventId, attendeeId, request, new BigDecimal("20.00"), "PENDING");
        assertThat(store.items(id)).containsExactly(new TicketSelection(ticketTypeId, 2));
        assertThat(jdbc.queryForObject("select event_id from registrations where id = ?",
                UUID.class, id)).isEqualTo(eventId);
    }

    private static String required(String name) {
        String value = System.getProperty(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Missing -D" + name);
        }
        return value;
    }
}
