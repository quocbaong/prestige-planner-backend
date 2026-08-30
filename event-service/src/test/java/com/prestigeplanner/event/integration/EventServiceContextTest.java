package com.prestigeplanner.event.integration;

import com.prestigeplanner.event.EventServiceApplication;
import com.prestigeplanner.event.client.*;
import com.prestigeplanner.event.config.*;
import com.prestigeplanner.event.dto.request.*;
import com.prestigeplanner.event.dto.response.*;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(
        classes = EventServiceApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {
            "spring.datasource.url=jdbc:h2:mem:event;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
            "spring.datasource.username=sa",
            "spring.datasource.password=",
            "spring.flyway.enabled=false",
            "spring.security.oauth2.resourceserver.jwt.jwk-set-uri=http://localhost:9999/jwks",
            "prestigeplanner.event.outbox.enabled=false",
            "prestigeplanner.event.metrics-consumer.enabled=false"
        })
class EventServiceContextTest {
    @Test
    void contextLoads() {}
}
