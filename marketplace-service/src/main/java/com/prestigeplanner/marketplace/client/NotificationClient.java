package com.prestigeplanner.marketplace.client;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

@Slf4j
@Component
public class NotificationClient {

    private final RestClient restClient;
    private final String internalToken;

    public NotificationClient(
            @Value("${prestigeplanner.notification-service-url:http://notification-service:8080}") String notificationUrl,
            @Value("${prestigeplanner.notification-internal-token:local-notification-token}") String internalToken
    ) {
        this.restClient = RestClient.builder().baseUrl(notificationUrl).build();
        this.internalToken = internalToken;
    }

    public void sendEvent(String eventType, Map<String, Object> payload) {
        try {
            Map<String, Object> request = Map.of(
                    "eventId", UUID.randomUUID().toString(),
                    "eventType", eventType,
                    "occurredAt", Instant.now().toString(),
                    "payload", payload
            );

            restClient.post()
                    .uri("/internal/notifications/events")
                    .header("X-Notification-Internal-Token", internalToken)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(request)
                    .retrieve()
                    .toBodilessEntity();
            log.info("Dispatched notification event: eventType={}", eventType);
        } catch (Exception ex) {
            log.warn("Failed to dispatch notification event {}: {}", eventType, ex.getMessage());
        }
    }
}

