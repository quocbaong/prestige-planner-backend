package com.prestigeplanner.payment.config;

import jakarta.annotation.PostConstruct;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
@Profile("prod")
public class ProductionSecretGuard {
    private static final List<String> REQUIRED = List.of(
            "PAYMENT_DB_WRITE_URL", "PAYMENT_DB_READ_URL", "PAYMENT_DB_USERNAME", "PAYMENT_DB_PASSWORD",
            "KAFKA_BOOTSTRAP_SERVERS", "KAFKA_SECURITY_PROTOCOL", "REDIS_URL", "MEDIA_BUCKET",
            "MANAGEMENT_OTLP_TRACING_ENDPOINT");

    @PostConstruct
    void failFastWhenSecretStoreInjectionIsMissing() {
        var missing = REQUIRED.stream().filter(key -> System.getenv(key) == null || System.getenv(key).isBlank()).toList();
        if (!missing.isEmpty()) throw new IllegalStateException("Production secret/config injection missing: " + missing);
    }
}
