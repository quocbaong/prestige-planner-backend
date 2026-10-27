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
            // PayOS is the only gateway, so all three credentials are required and checked here as well:
            // this guard reads the environment directly, which catches a deployment whose config map is
            // bound but whose process environment is empty.
            "PAYOS_CLIENT_ID", "PAYOS_API_KEY", "PAYOS_CHECKSUM_KEY");

    @PostConstruct
    void failFastWhenSecretStoreInjectionIsMissing() {
        var missing = REQUIRED.stream().filter(key -> System.getenv(key) == null || System.getenv(key).isBlank()).toList();
        if (!missing.isEmpty()) throw new IllegalStateException("Production secret/config injection missing: " + missing);
        // The local default is in every developer's shell history and in this repository. A production
        // deployment that keeps it lets any caller settle an authorisation.
        if ("local-payment-token".equals(System.getenv("PAYMENT_SERVICE_TOKEN")))
            throw new IllegalStateException("PAYMENT_SERVICE_TOKEN must not be the local default in production");
        WebhookUrlPolicy.validateProductionUrl(System.getenv("PAYOS_WEBHOOK_URL"));
    }
}
