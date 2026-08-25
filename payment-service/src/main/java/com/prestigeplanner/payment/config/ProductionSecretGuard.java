package com.prestigeplanner.payment.config;

import jakarta.annotation.PostConstruct;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
@Profile("prod")
public class ProductionSecretGuard {
    private static final List<String> REQUIRED = List.of(
            "PAYMENT_DATABASE_URL", "PAYMENT_DB_USERNAME", "PAYMENT_DB_PASSWORD",
            "AUTH_JWKS_URI", "AUTH_ISSUER", "PAYMENT_SERVICE_TOKEN",
            "MANAGEMENT_OTLP_TRACING_ENDPOINT");

    @PostConstruct
    void failFastWhenSecretStoreInjectionIsMissing() {
        var missing = REQUIRED.stream().filter(key -> System.getenv(key) == null || System.getenv(key).isBlank()).toList();
        if (!missing.isEmpty()) throw new IllegalStateException("Production secret/config injection missing: " + missing);
    }
}
