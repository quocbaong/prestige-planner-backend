package com.prestigeplanner.payment.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;

@Component
public class EventDirectoryClient {
    private final RestClient events;
    private final String token;

    public EventDirectoryClient(RestClient.Builder builder,
            @Value("${prestigeplanner.payment.event-service-url:http://localhost:8083}") String url,
            @Value("${prestigeplanner.payment.event-compatibility-token:local-event-token}") String token,
            @Value("${prestigeplanner.clients.connect-timeout-ms:1000}") long connectTimeout,
            @Value("${prestigeplanner.clients.read-timeout-ms:2000}") long readTimeout) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofMillis(connectTimeout));
        factory.setReadTimeout(Duration.ofMillis(readTimeout));
        this.events = builder.baseUrl(url).requestFactory(factory).build();
        this.token = token;
    }

    public EventSnapshot get(UUID eventId) {
        try {
            EventSnapshot event = events.get().uri("/api/v1/internal/events/{id}/ownership", eventId)
                    .header("X-Service-Token", token).retrieve().body(EventSnapshot.class);
            if (event == null || !eventId.equals(event.eventId())) {
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Cannot verify event for escrow release");
            }
            return event;
        } catch (RestClientException ex) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Cannot verify event for escrow release", ex);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record EventSnapshot(UUID eventId, UUID organizerId, String title, String status, Instant startDate, Instant endDate) { }
}
