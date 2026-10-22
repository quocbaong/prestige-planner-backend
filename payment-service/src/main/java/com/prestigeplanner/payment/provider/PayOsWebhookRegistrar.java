package com.prestigeplanner.payment.provider;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Registers the service's callback URL with PayOS once the application can serve it.
 *
 * <p>The URL is configuration, not code: a laptop exposes it through a tunnel and production exposes it
 * through the gateway, and each environment must be able to change it without a rebuild. When it is not
 * supplied the webhook URL has to be set in the PayOS dashboard instead, so the absence is logged rather
 * than treated as a startup failure -- the service can still create payment links.
 *
 * <p>A failed registration is logged and swallowed for the same reason: PayOS being unreachable must not
 * keep this service from starting, and the next restart retries.
 */
@Component
public class PayOsWebhookRegistrar {
    private static final Logger log = LoggerFactory.getLogger(PayOsWebhookRegistrar.class);

    private final PayOsPaymentStrategy payos;
    private final String webhookUrl;

    public PayOsWebhookRegistrar(PayOsPaymentStrategy payos,
                                 @Value("${prestigeplanner.payment.payos.webhook-url:}") String webhookUrl) {
        this.payos = payos;
        this.webhookUrl = webhookUrl;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void register() {
        if (webhookUrl == null || webhookUrl.isBlank()) {
            log.info("PAYOS_WEBHOOK_URL is not set; configure the callback URL in the PayOS dashboard");
            return;
        }
        try {
            payos.confirmWebhook(webhookUrl);
            log.info("Registered PayOS webhook {}", webhookUrl);
        } catch (RuntimeException e) {
            log.warn("Could not register PayOS webhook {}: {}", webhookUrl, e.toString());
        }
    }
}
