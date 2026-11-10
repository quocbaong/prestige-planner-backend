package com.prestigeplanner.order.integration;

import com.prestigeplanner.order.OrderServiceApplication;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@EnabledIfEnvironmentVariable(named = "ORDER_STATUS_TEST_SCHEMA", matches = ".+")
@SpringBootTest(classes = OrderServiceApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.autoconfigure.exclude=org.springframework.boot.autoconfigure.kafka.KafkaAutoConfiguration",
                "spring.flyway.enabled=true", "spring.jpa.hibernate.ddl-auto=validate", "prestigeplanner.order.persistence-enabled=true"})
class OrderAttendeeStatusIntegrationTest {
    private static final String TOKEN = "order-status-integration-token";
    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        String url = "jdbc:postgresql://127.0.0.1:55432/order_db?currentSchema=" + System.getenv("ORDER_STATUS_TEST_SCHEMA");
        properties.add("spring.datasource.url", () -> url);
        properties.add("spring.datasource.username", () -> "order_owner");
        properties.add("spring.datasource.password", () -> System.getenv("ORDER_DB_PASSWORD"));
        properties.add("spring.flyway.url", () -> url);
        properties.add("spring.flyway.user", () -> "order_owner");
        properties.add("spring.flyway.password", () -> System.getenv("ORDER_DB_PASSWORD"));
        properties.add("prestigeplanner.order.ticket-compatibility-token", () -> TOKEN);
    }

    @Autowired TestRestTemplate http;
    @Autowired JdbcTemplate jdbc;
    @MockBean KafkaTemplate<String, String> kafka;

    @Test
    void serviceTokenAndConfirmedRegistrationAreEnforced() {
        UUID event = UUID.randomUUID(), attendee = UUID.randomUUID();
        String path = "/api/v1/internal/orders/events/" + event + "/attendees/" + attendee + "/status";
        assertThat(http.getForEntity(path, Map.class).getStatusCode().is4xxClientError()).isTrue();
        HttpHeaders headers = new HttpHeaders();
        headers.set("X-Service-Token", TOKEN);
        var request = new HttpEntity<>(headers);
        var before = http.exchange(path, HttpMethod.GET, request, Map.class);
        assertThat(before.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(before.getBody()).containsEntry("hasConfirmedTicket", false).containsEntry("registrationCode", null);
        jdbc.update("insert into registrations(id,event_id,attendee_id,status,total_amount,final_amount,order_number,confirmed_at) "
                + "values (?,?,?,'CONFIRMED',0,0,'TEST-ORDER',now())", UUID.randomUUID(), event, attendee);
        var after = http.exchange(path, HttpMethod.GET, request, Map.class);
        assertThat(after.getBody()).containsEntry("hasConfirmedTicket", true).containsEntry("registrationCode", "TEST-ORDER");
    }
}
