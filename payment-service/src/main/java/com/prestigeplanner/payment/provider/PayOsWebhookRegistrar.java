package com.prestigeplanner.payment.provider;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;

/**
 * Registers the service's callback URL with PayOS once the application can serve it.
 *
 * <p>The URL is configuration, not code: a laptop exposes it through a tunnel and production exposes it
 * through the gateway, and each environment must be able to change it without a rebuild. When it is not
 * supplied the webhook URL has to be set in the PayOS dashboard instead, so the absence is logged rather
 * than treated as a startup failure -- the service can still create payment links.
 *
 * <p>A failed registration is logged and swallowed for the same reason: PayOS being unreachable must not
 * keep this service from starting. It is retried on a timer: on a cold start the gateway is still down when
 * this service becomes ready, so the first attempt fails for a reason that clears a minute later.
 */
@Component
public class PayOsWebhookRegistrar {
    private static final Logger log = LoggerFactory.getLogger(PayOsWebhookRegistrar.class);

    public enum Status {
        NOT_STARTED,
        NOT_CONFIGURED,
        REGISTERED,
        FAILED
    }

    /** The latest registration attempt, exposed through health and info endpoints. */
    public record Registration(Status status, String url, String error, Instant registeredAt) { }

    private final PayOsPaymentStrategy payos;
    private final String webhookUrl;
    private volatile Registration registration =
            new Registration(Status.NOT_STARTED, null, null, null);

    public PayOsWebhookRegistrar(PayOsPaymentStrategy payos,
                                 @Value("${prestigeplanner.payment.payos.webhook-url:}") String webhookUrl) {
        this.payos = payos;
        this.webhookUrl = webhookUrl;
    }

    public Registration registration() {
        return registration;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void register() {
        if (webhookUrl == null || webhookUrl.isBlank()) {
            registration = new Registration(Status.NOT_CONFIGURED, null, null, null);
            log.info("PAYOS_WEBHOOK_URL is not set; configure the callback URL in the PayOS dashboard");
            return;
        }
        try {
            payos.confirmWebhook(webhookUrl);
            registration = new Registration(Status.REGISTERED, webhookUrl, null, Instant.now());
            log.info("Registered PayOS webhook {}", webhookUrl);
        } catch (RuntimeException e) {
            registration = new Registration(Status.FAILED, webhookUrl, e.toString(), null);
            log.warn("Could not register PayOS webhook {}: {}", webhookUrl, e.toString());
        }
    }

    /** Tries again while the last attempt failed; a registered or unconfigured callback is left alone. */
    @Scheduled(initialDelayString = "${prestigeplanner.payment.payos.webhook-retry-ms:30000}",
               fixedDelayString = "${prestigeplanner.payment.payos.webhook-retry-ms:30000}")
    public void retryIfFailed() {
        if (registration.status() == Status.FAILED) {
            register();
        }
    }
}
