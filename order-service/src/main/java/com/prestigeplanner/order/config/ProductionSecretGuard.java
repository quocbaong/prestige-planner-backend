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
                    "CORE_DB_WRITE_URL",
                    "CORE_DB_READ_URL",
                    "CORE_DB_USERNAME",
                    "CORE_DB_PASSWORD",
                    "KAFKA_BOOTSTRAP_SERVERS",
                    "KAFKA_SECURITY_PROTOCOL",
                    "REDIS_URL",
                    "MEDIA_BUCKET",
                    "MANAGEMENT_OTLP_TRACING_ENDPOINT");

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
