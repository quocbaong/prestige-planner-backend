package com.prestigeplanner.payment.config;

import java.net.URI;
import java.net.URISyntaxException;

/**
 * Production callback URLs must be reachable by PayOS, so they must be public HTTPS.
 *
 * <p>A blank value is allowed because the callback may be configured in the PayOS dashboard instead.
 * When a value is supplied, it must point at the gateway's webhook route; the loopback binds used by
 * the production compose file are only reachable behind a TLS reverse proxy.
 */
public final class WebhookUrlPolicy {
    private static final String WEBHOOK_PATH = "/api/v1/payments/webhooks/";

    private WebhookUrlPolicy() { }

    public static void validateProductionUrl(String value) {
        if (value == null || value.isBlank()) return;
        URI uri;
        try {
            uri = new URI(value.trim());
        } catch (URISyntaxException invalid) {
            throw new IllegalStateException("PAYOS_WEBHOOK_URL is not a valid URI", invalid);
        }
        if (!"https".equalsIgnoreCase(uri.getScheme()))
            throw new IllegalStateException("PAYOS_WEBHOOK_URL must use https in production");
        String host = uri.getHost();
        if (host == null || host.isBlank())
            throw new IllegalStateException("PAYOS_WEBHOOK_URL must name a public host");
        if (isLoopback(host))
            throw new IllegalStateException("PAYOS_WEBHOOK_URL must not point at loopback in production");
        String path = uri.getPath();
        if (path == null || !path.contains(WEBHOOK_PATH))
            throw new IllegalStateException(
                    "PAYOS_WEBHOOK_URL must target the gateway webhook route " + WEBHOOK_PATH);
    }

    private static boolean isLoopback(String host) {
        return "localhost".equalsIgnoreCase(host)
                || "127.0.0.1".equals(host)
                || "0.0.0.0".equals(host)
                || "::1".equals(host)
                || host.endsWith(".localhost");
    }
}
