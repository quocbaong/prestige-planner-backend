package com.prestigeplanner.event.client;

import com.prestigeplanner.event.dto.request.*;
import com.prestigeplanner.event.dto.response.*;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.server.ResponseStatusException;

import java.util.Arrays;
import java.util.List;
import java.util.UUID;

public interface TicketCatalogPort {
    /**
     * Ensures the event owns at least one ticket type, then returns the event's complete
     * ticket catalog. ticket-service seeds a "Standard" type only when the event has none,
     * so the result is never empty and callers may project the whole list.
     */
    List<TicketCatalogSnapshot> ensureTicketCatalog(UUID eventId, UUID organizerId);

    List<TicketCatalogSnapshot> snapshots(UUID eventId);
}

@Component
class TicketServiceCatalogClient implements TicketCatalogPort {
    private final RestClient client;
    private final String serviceToken;

    TicketServiceCatalogClient(
            RestClient.Builder builder,
            @Value("${prestigeplanner.event.ticket-compatibility-url:http://localhost:8084}")
                    String baseUrl,
            @Value("${prestigeplanner.event.ticket-compatibility-token:local-ticket-token}")
                    String serviceToken) {
        this.client = builder.baseUrl(baseUrl).build();
        this.serviceToken = serviceToken;
    }

    @Override
    public List<TicketCatalogSnapshot> ensureTicketCatalog(UUID eventId, UUID organizerId) {
        try {
            TicketCatalogSnapshot[] snapshots =
                    client.post()
                            .uri(
                                    "/api/v1/internal/event-compatibility/events/{eventId}/ensure-default-ticket",
                                    eventId)
                            .header("X-Service-Token", serviceToken)
                            .header("X-Organizer-Id", organizerId.toString())
                            .header(
                                    "Idempotency-Key",
                                    "event-publish:" + eventId + ":default-ticket")
                            .retrieve()
                            .body(TicketCatalogSnapshot[].class);
            if (snapshots == null || snapshots.length == 0)
                throw new ResponseStatusException(
                        HttpStatus.BAD_GATEWAY,
                        "Ticket compatibility command returned an empty ticket catalog");
            return Arrays.asList(snapshots);
        } catch (RestClientResponseException ex) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_GATEWAY,
                    "Ticket compatibility command failed with status " + ex.getStatusCode().value(),
                    ex);
        } catch (RestClientException ex) {
            // Catching only RestClientResponseException let message-conversion failures escape
            // this translation and surface as an opaque 500 instead of a 502.
            throw new ResponseStatusException(
                    HttpStatus.BAD_GATEWAY,
                    "Ticket compatibility command returned an unreadable response",
                    ex);
        }
    }

    @Override
    public List<TicketCatalogSnapshot> snapshots(UUID eventId) {
        try {
            TicketCatalogSnapshot[] snapshots =
                    client.get()
                            .uri(
                                    "/api/v1/internal/event-compatibility/events/{eventId}/ticket-types",
                                    eventId)
                            .header("X-Service-Token", serviceToken)
                            .retrieve()
                            .body(TicketCatalogSnapshot[].class);
            return snapshots == null ? List.of() : Arrays.asList(snapshots);
        } catch (RestClientResponseException ex) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_GATEWAY,
                    "Ticket compatibility read failed with status " + ex.getStatusCode().value(),
                    ex);
        } catch (RestClientException ex) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_GATEWAY,
                    "Ticket compatibility read returned an unreadable response",
                    ex);
        }
    }
}
