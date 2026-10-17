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
            "MANAGEMENT_OTLP_TRACING_ENDPOINT",
            // The gateway. PAYOS_ENABLED is in this list on purpose: without it the flag defaults to false,
            // PayOS is never registered, and the only provider left in production is the sandbox one -- a
            // deployment that takes money through a gateway that does not exist. Absent keys fail the boot
            // instead, which is the loud version of the same mistake.
            "PAYOS_ENABLED", "PAYOS_CLIENT_ID", "PAYOS_API_KEY", "PAYOS_CHECKSUM_KEY");

    @PostConstruct
    void failFastWhenSecretStoreInjectionIsMissing() {
        var missing = REQUIRED.stream().filter(key -> System.getenv(key) == null || System.getenv(key).isBlank()).toList();
        if (!missing.isEmpty()) throw new IllegalStateException("Production secret/config injection missing: " + missing);
        // Presence is not enough for the gateway switch: PAYOS_ENABLED=false is a present, non-blank value
        // that leaves the sandbox provider as the only one in production. Check what it says.
        if (!"true".equalsIgnoreCase(System.getenv("PAYOS_ENABLED")))
            throw new IllegalStateException("PAYOS_ENABLED must be true in production, but it is: "
                    + System.getenv("PAYOS_ENABLED"));
    }
}
