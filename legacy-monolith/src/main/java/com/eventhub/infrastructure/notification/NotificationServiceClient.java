package com.eventhub.infrastructure.notification;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.Map;

@Component
public class NotificationServiceClient {
    private final RestClient client;
    private final String token;
    private final boolean enabled;

    public NotificationServiceClient(RestClient.Builder builder,
                                     @Value("${notification.service-url:http://localhost:8088}") String url,
                                     @Value("${notification.internal-token:local-phase8-notification-token}") String token,
                                     @Value("${notification.events-enabled:false}") boolean enabled) {
        this.client = builder.baseUrl(url).build(); this.token = token; this.enabled = enabled;
    }

    public void event(Map<String, Object> envelope) {
        if (!enabled) return;
        try {
            client.post().uri("/internal/notifications/events").header("X-Notification-Internal-Token", token)
                    .body(envelope).retrieve().toBodilessEntity();
        } catch (Exception ex) {
            // Compatibility/debug path only. Durable production events are published by source outboxes.
            throw new IllegalStateException("Notification HTTP compatibility relay failed", ex);
        }
    }

    public void email(String idempotencyKey, String to, String subject, String template, Map<String, Object> variables) {
        if (!enabled) return;
        try {
            client.post().uri("/internal/notifications/emails").header("X-Notification-Internal-Token", token)
                    .body(Map.of("idempotencyKey", idempotencyKey, "to", to, "subject", subject, "template", template, "variables", variables))
                    .retrieve().toBodilessEntity();
        } catch (Exception ex) {
            throw new IllegalStateException("Notification HTTP compatibility email relay failed", ex);
        }
    }
}
