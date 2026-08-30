package com.prestigeplanner.order.config;

import com.prestigeplanner.order.dto.request.*;
import com.prestigeplanner.order.dto.response.*;

import jakarta.annotation.PostConstruct;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
@Profile("prod")
public class ProductionSecretGuard {
    private static final List<String> REQUIRED =
            List.of(
                    "ORDER_DATABASE_URL",
                    "ORDER_DB_USERNAME",
                    "ORDER_DB_PASSWORD",
                    "SPRING_KAFKA_BOOTSTRAP_SERVERS",
                    "AUTH_JWKS_URI",
                    "AUTH_ISSUER",
                    "TICKET_COMPATIBILITY_TOKEN",
                    "EVENT_COMPATIBILITY_TOKEN",
                    "PAYMENT_SERVICE_TOKEN");

    @PostConstruct
    void failFastWhenSecretStoreInjectionIsMissing() {
        var missing =
                REQUIRED.stream()
                        .filter(key -> System.getenv(key) == null || System.getenv(key).isBlank())
                        .toList();
        if (!missing.isEmpty())
            throw new IllegalStateException(
                    "Production secret/config injection missing: " + missing);
    }
}
