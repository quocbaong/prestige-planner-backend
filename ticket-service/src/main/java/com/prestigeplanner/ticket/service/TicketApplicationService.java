package com.prestigeplanner.ticket.service;

import com.prestigeplanner.ticket.dto.request.*;
import com.prestigeplanner.ticket.dto.response.*;
import com.prestigeplanner.ticket.repository.TicketRepository;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;

@Service
@ConditionalOnProperty(name = "prestigeplanner.ticket.persistence-enabled", havingValue = "true")
public class TicketApplicationService {
    private final TicketRepository store;
    private final RestClient event;
    private final String eventToken;
    private final TicketConfirmationService confirmation;

    public TicketApplicationService(
            TicketRepository store, Environment env, TicketConfirmationService confirmation) {
        this.store = store;
        this.event =
                RestClient.builder()
                        .baseUrl(
                                env.getProperty(
                                        "prestigeplanner.ticket.event-service-url",
                                        "http://localhost:8083"))
                        .build();
        this.eventToken =
                env.getProperty(
                        "prestigeplanner.ticket.event-compatibility-token",
                        "local-event-token");
        this.confirmation = confirmation;
    }

    public List<TicketTypeResponse> list(UUID eventId) {
        return store.types(eventId).stream().map(store::response).toList();
    }

    public List<TicketTypeResponse> list(UUID eventId, UUID organizerId) {
        ensureOwner(eventId, organizerId);
        return list(eventId);
    }

    public TicketTypeResponse create(UUID eventId, CreateTicketTypeRequest r) {
        return createUnchecked(eventId, r);
    }

    public TicketTypeResponse create(UUID eventId, UUID organizerId, CreateTicketTypeRequest r) {
        ensureOwner(eventId, organizerId);
        return createUnchecked(eventId, r);
    }

    private TicketTypeResponse createUnchecked(UUID eventId, CreateTicketTypeRequest r) {
        if (r.getName() == null
                || r.getName().isBlank()
                || r.getTotalQuantity() == null
                || r.getTotalQuantity() < 0) throw badRequest("Invalid ticket type");
        return store.response(store.type(store.insertType(eventId, r)));
    }

    public TicketTypeResponse update(UUID eventId, UUID id, UpdateTicketTypeRequest r) {
        return updateUnchecked(eventId, id, r);
    }

    public TicketTypeResponse update(
            UUID eventId, UUID organizerId, UUID id, UpdateTicketTypeRequest r) {
        ensureOwner(eventId, organizerId);
        return updateUnchecked(eventId, id, r);
    }

    private TicketTypeResponse updateUnchecked(UUID eventId, UUID id, UpdateTicketTypeRequest r) {
        Map<String, Object> t = store.type(id);
        if (!eventId.equals(uuid(t, "event_id"))) throw notFound("Ticket type not found for event");
        if (r.getTotalQuantity() != null && r.getTotalQuantity() < integer(t, "sold_quantity"))
            throw conflict("Cannot reduce total quantity below sold quantity");
        store.updateType(id, r);
        return store.response(store.type(id));
    }

    public void delete(UUID eventId, UUID id) {
        deleteUnchecked(eventId, id);
    }

    public void delete(UUID eventId, UUID organizerId, UUID id) {
        // An event that is on sale has to keep something to sell. Deleting the last type would
        // leave a PUBLISHED event with an empty catalogue, and every public read - plus the
        // organizer's own list - labels an event with no ticket types as "free", so the event
        // would advertise itself as free while nothing was on sale at all.
        if ("PUBLISHED".equals(ensureOwner(eventId, organizerId).getStatus())
                && store.types(eventId).size() <= 1)
            throw conflict("Cannot delete the last ticket type of a published event");
        deleteUnchecked(eventId, id);
    }

    private void deleteUnchecked(UUID eventId, UUID id) {
        Map<String, Object> t = store.type(id);
        if (!eventId.equals(uuid(t, "event_id"))) throw notFound("Ticket type not found for event");
        store.deleteType(id);
    }

    public TicketQuoteResponse quote(TicketQuoteRequest r) {
        return store.quote(r);
    }

    public List<TicketItemResponse> issue(IssueTicketRequest r) {
        List<TicketItemResponse> items = store.issue(r);
        return Boolean.TRUE.equals(r.getConfirmed())
                ? confirmation.confirm(r.getRegistrationId())
                : items;
    }

    public List<TicketItemResponse> repairIssue(RepairIssueRequest r) {
        return store.repairIssue(r);
    }

    public FulfillmentStateResponse fulfillment(FulfillmentStateRequest r) {
        return store.fulfillment(r);
    }

    public List<TicketItemResponse> confirm(UUID id) {
        return confirmation.confirm(id);
    }

    public List<TicketItemResponse> tickets(UUID id) {
        return store.tickets(id);
    }

    public TicketItemResponse checkin(CheckInRequest r) {
        return store.checkin(r, null);
    }

    public TicketItemResponse checkin(CheckInRequest r, UUID organizerId) {
        ensureOwner(r.getEventId(), organizerId);
        return store.checkin(r, organizerId);
    }

    public TicketMetricResponse metrics(UUID id) {
        return store.metrics(id);
    }

    public TicketMetricResponse metrics(UUID id, UUID organizerId) {
        ensureOwner(id, organizerId);
        return metrics(id);
    }

    public TicketReportResponse report(UUID eventId) {
        return new TicketReportResponse(
                eventId,
                "Ticket",
                store.metrics(eventId),
                list(eventId),
                store.ticketsByEvent(eventId));
    }

    public TicketReportResponse report(UUID eventId, UUID organizerId) {
        ensureOwner(eventId, organizerId);
        return report(eventId);
    }

    private EventOwnershipResponse ensureOwner(UUID eventId, UUID organizerId) {
        EventOwnershipResponse ownership;
        try {
            ownership =
                    event.get()
                            .uri("/api/v1/internal/events/{id}/ownership", eventId)
                            .header("X-Service-Token", eventToken)
                            .retrieve()
                            .body(EventOwnershipResponse.class);
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().value() == HttpStatus.NOT_FOUND.value())
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Event not found", e);
            throw new ResponseStatusException(
                    HttpStatus.BAD_GATEWAY, "Event ownership unavailable", e);
        } catch (RuntimeException e) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_GATEWAY, "Event ownership unavailable", e);
        }
        if (ownership == null)
            throw new ResponseStatusException(
                    HttpStatus.BAD_GATEWAY, "Event ownership unavailable");
        if (!organizerId.equals(ownership.getOrganizerId()))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Organizer does not own event");
        return ownership;
    }

    private UUID uuid(Map<String, Object> values, String key) {
        Object value = values.get(key);
        return value instanceof UUID id ? id : UUID.fromString(String.valueOf(value));
    }

    private int integer(Map<String, Object> values, String key) {
        return ((Number) values.get(key)).intValue();
    }

    private ResponseStatusException badRequest(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }

    private ResponseStatusException conflict(String message) {
        return new ResponseStatusException(HttpStatus.CONFLICT, message);
    }

    private ResponseStatusException notFound(String message) {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, message);
    }
}
