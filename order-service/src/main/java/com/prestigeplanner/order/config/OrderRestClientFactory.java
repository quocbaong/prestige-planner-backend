package com.prestigeplanner.order.config;

import org.springframework.boot.web.client.ClientHttpRequestFactories;
import org.springframework.boot.web.client.ClientHttpRequestFactorySettings;
import org.springframework.core.env.Environment;
import org.springframework.web.client.RestClient;

import java.time.Duration;

/**
 * Builds the service-to-service HTTP clients with bounded connect/read timeouts.
 *
 * <p>A bare {@link RestClient} has no timeout. In this service several of those calls happen while a
 * database transaction is open, so a hung peer is not just a slow request: it holds a pooled connection
 * and a registration row lock until the client gives up. The timeout is therefore part of the lock
 * budget, not a performance nicety.
 */
public final class OrderRestClientFactory {
    private static final long DEFAULT_CONNECT_TIMEOUT_MS = 1_000L;
    private static final long DEFAULT_READ_TIMEOUT_MS = 5_000L; // a cold peer right after a restart answers its first call in 2s+

    private OrderRestClientFactory() { }

    public static RestClient create(Environment env, String baseUrl) {
        long connectMs = env.getProperty("prestigeplanner.order.connect-timeout-ms",
                Long.class, DEFAULT_CONNECT_TIMEOUT_MS);
        long readMs = env.getProperty("prestigeplanner.order.read-timeout-ms",
                Long.class, DEFAULT_READ_TIMEOUT_MS);
        ClientHttpRequestFactorySettings settings = ClientHttpRequestFactorySettings.DEFAULTS
                .withConnectTimeout(Duration.ofMillis(Math.max(1, connectMs)))
                .withReadTimeout(Duration.ofMillis(Math.max(1, readMs)));
        return RestClient.builder()
                .baseUrl(baseUrl)
                .requestFactory(ClientHttpRequestFactories.get(settings))
                .build();
    }
}
