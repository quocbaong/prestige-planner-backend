package com.prestigeplanner.ticket;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.server.ResponseStatusException;
import java.math.BigDecimal;
import java.util.*;

@Service
@ConditionalOnProperty(name="prestigeplanner.ticket.persistence-enabled", havingValue="true")
class TicketApplicationService {
    private final TicketStore store; private final RestClient event; private final String eventToken; private final TicketConfirmationService confirmation;
    TicketApplicationService(TicketStore store,Environment env,TicketConfirmationService confirmation){this.store=store;this.event=RestClient.builder().baseUrl(env.getProperty("prestigeplanner.ticket.event-service-url","http://localhost:8083")).build();this.eventToken=env.getProperty("prestigeplanner.ticket.event-compatibility-token","local-phase5-compatibility-token");this.confirmation=confirmation;}
    List<TicketTypeResponse> list(UUID eventId){return store.types(eventId).stream().map(store::response).toList();}List<TicketTypeResponse> list(UUID eventId,UUID organizerId){ensureOwner(eventId,organizerId);return list(eventId);}
    TicketTypeResponse create(UUID eventId,TicketTypeRequest r){return createUnchecked(eventId,r);}TicketTypeResponse create(UUID eventId,UUID organizerId,TicketTypeRequest r){ensureOwner(eventId,organizerId);return createUnchecked(eventId,r);}private TicketTypeResponse createUnchecked(UUID eventId,TicketTypeRequest r){if(r.name()==null||r.name().isBlank()||r.totalQuantity()==null||r.totalQuantity()<0)throw TicketStore.bad("Invalid ticket type");return store.response(store.type(store.insertType(eventId,r)));}
    TicketTypeResponse update(UUID eventId,UUID id,TicketTypeUpdate r){return updateUnchecked(eventId,id,r);}TicketTypeResponse update(UUID eventId,UUID organizerId,UUID id,TicketTypeUpdate r){ensureOwner(eventId,organizerId);return updateUnchecked(eventId,id,r);}private TicketTypeResponse updateUnchecked(UUID eventId,UUID id,TicketTypeUpdate r){Map<String,Object> t=store.type(id);if(!eventId.equals(TicketStore.uuid(t,"event_id")))throw TicketStore.nf("Ticket type not found for event");if(r.totalQuantity()!=null&&r.totalQuantity()<TicketStore.integer(t,"sold_quantity"))throw TicketStore.conflict("Cannot reduce total quantity below sold quantity");store.updateType(id,r);return store.response(store.type(id));}
    void delete(UUID eventId,UUID id){deleteUnchecked(eventId,id);}void delete(UUID eventId,UUID organizerId,UUID id){ensureOwner(eventId,organizerId);deleteUnchecked(eventId,id);}private void deleteUnchecked(UUID eventId,UUID id){Map<String,Object> t=store.type(id);if(!eventId.equals(TicketStore.uuid(t,"event_id")))throw TicketStore.nf("Ticket type not found for event");store.deleteType(id);}
    TicketQuoteResponse quote(TicketQuoteRequest r){return store.quote(r);}
    List<TicketItem> issue(IssueTicketRequest r){List<TicketItem> items=store.issue(r);return Boolean.TRUE.equals(r.confirmed())?confirmation.confirm(r.registrationId()):items;}
    List<TicketItem> repairIssue(RepairIssueRequest r){return store.repairIssue(r);}
    FulfillmentStateResponse fulfillment(FulfillmentStateRequest r){return store.fulfillment(r);}
    List<TicketItem> confirm(UUID id){return confirmation.confirm(id);}List<TicketItem> tickets(UUID id){return store.tickets(id);}TicketItem checkin(CheckinRequest r){return store.checkin(r,null);}TicketItem checkin(CheckinRequest r,UUID organizerId){ensureOwner(r.eventId(),organizerId);return store.checkin(r,organizerId);}
    TicketMetricResponse metrics(UUID id){return store.metrics(id);}TicketMetricResponse metrics(UUID id,UUID organizerId){ensureOwner(id,organizerId);return metrics(id);}TicketReportResponse report(UUID eventId){return new TicketReportResponse(eventId,"Ticket",store.metrics(eventId),list(eventId),store.ticketsByEvent(eventId));}TicketReportResponse report(UUID eventId,UUID organizerId){ensureOwner(eventId,organizerId);return report(eventId);}
    List<TicketTypeResponse> ensureDefault(UUID eventId){if(store.types(eventId).isEmpty())create(eventId,new TicketTypeRequest("Standard",null,BigDecimal.ZERO,100,5,null,null));return list(eventId);}
    private void ensureOwner(UUID eventId,UUID organizerId){EventOwnership ownership;try{ownership=event.get().uri("/api/v1/internal/events/{id}/ownership",eventId).header("X-Service-Token",eventToken).retrieve().body(EventOwnership.class);}catch(RestClientResponseException e){if(e.getStatusCode().value()==HttpStatus.NOT_FOUND.value())throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Event not found",e);throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,"Event ownership unavailable",e);}catch(RuntimeException e){throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,"Event ownership unavailable",e);}if(ownership==null)throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,"Event ownership unavailable");if(!organizerId.equals(ownership.organizerId()))throw new ResponseStatusException(HttpStatus.FORBIDDEN,"Organizer does not own event");}
}
