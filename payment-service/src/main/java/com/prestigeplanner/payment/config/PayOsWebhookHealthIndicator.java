package com.prestigeplanner.payment.config;

import com.prestigeplanner.payment.provider.PayOsWebhookRegistrar;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.boot.actuate.info.Info;
import org.springframework.boot.actuate.info.InfoContributor;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

/**
 * Makes the callback registration visible instead of leaving it in a log line.
 *
 * <p>Payment links can be created while the callback URL is broken, so an application that is merely
 * "running" is not necessarily able to take money safely. In production a configured-but-failed
 * registration marks readiness DOWN; local and development stay UP so a developer can still work with a
 * dashboard-configured URL or no tunnel at all. The details also appear on {@code /actuator/info}.
 */
@Component("payOsWebhook")
public class PayOsWebhookHealthIndicator implements HealthIndicator, InfoContributor {
    private final PayOsWebhookRegistrar registrar;
    private final Environment environment;

    public PayOsWebhookHealthIndicator(PayOsWebhookRegistrar registrar, Environment environment) {
        this.registrar = registrar;
        this.environment = environment;
    }

    @Override
    public Health health() {
        PayOsWebhookRegistrar.Registration state = registrar.registration();
        boolean prod = environment.acceptsProfiles(Profiles.of("prod"));
        boolean failedInProd = prod && PayOsWebhookRegistrar.Status.FAILED.equals(state.status());

        Health.Builder health = failedInProd ? Health.down() : Health.up();
        health.withDetail("status", state.status().name());
        if (state.url() != null) health.withDetail("url", state.url());
        if (state.error() != null) health.withDetail("error", state.error());
        if (state.registeredAt() != null) health.withDetail("registeredAt", state.registeredAt());
        if (PayOsWebhookRegistrar.Status.NOT_CONFIGURED.equals(state.status())) {
            health.withDetail("note",
                    "PAYOS_WEBHOOK_URL is not set; ensure the PayOS dashboard has the callback URL");
        }
        return health.build();
    }

    @Override
    public void contribute(Info.Builder builder) {
        builder.withDetail("payosWebhook", registrar.registration());
    }
}
