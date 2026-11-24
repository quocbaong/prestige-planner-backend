package com.prestigeplanner.event.client;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.UUID;

@Slf4j
@Component
public class TicketServiceAccessClient implements TicketAccessPort {
    private final RestClient client;
    private final String serviceToken;

    public TicketServiceAccessClient(
            RestClient.Builder builder,
            @Value("${prestigeplanner.event.ticket-compatibility-url:http://localhost:8084}") String baseUrl,
            @Value("${prestigeplanner.event.ticket-compatibility-token:local-ticket-token}") String serviceToken) {
        this.client = builder.baseUrl(baseUrl).build();
        this.serviceToken = serviceToken;
    }

    @Override
    public TicketAccessSnapshot checkAccess(UUID eventId, String email) {
        try {
            TicketAccessSnapshot res = client.get()
                    .uri(uriBuilder -> uriBuilder
                            .path("/api/v1/internal/events/{eventId}/tickets/access-check")
                            .queryParam("email", email)
                            .build(eventId))
                    .header("X-Service-Token", serviceToken)
                    .retrieve()
                    .body(TicketAccessSnapshot.class);
            return res != null ? res : TicketAccessSnapshot.notFound();
        } catch (Exception ex) {
            log.error("Failed to check ticket access from ticket-service: eventId={}, email={}, err={}", eventId, email, ex.getMessage());
            return TicketAccessSnapshot.notFound();
        }
    }

    @Override
    public TicketAccessSnapshot onlineCheckIn(UUID eventId, String email) {
        try {
            TicketAccessSnapshot res = client.post()
                    .uri(uriBuilder -> uriBuilder
                            .path("/api/v1/internal/events/{eventId}/tickets/online-check-in")
                            .queryParam("email", email)
                            .build(eventId))
                    .header("X-Service-Token", serviceToken)
                    .retrieve()
                    .body(TicketAccessSnapshot.class);
            return res != null ? res : TicketAccessSnapshot.notFound();
        } catch (Exception ex) {
            log.error("Failed to perform online check-in from ticket-service: eventId={}, email={}, err={}", eventId, email, ex.getMessage());
            return TicketAccessSnapshot.notFound();
        }
    }
}
