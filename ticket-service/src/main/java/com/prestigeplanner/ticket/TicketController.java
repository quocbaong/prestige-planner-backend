package com.prestigeplanner.ticket;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

@RestController
@ConditionalOnProperty(name="prestigeplanner.ticket.persistence-enabled", havingValue="true")
class TicketController {
    private final TicketApplicationService service;private final byte[] token;
    TicketController(TicketApplicationService service,Environment env){this.service=service;this.token=env.getProperty("prestigeplanner.ticket.compatibility-token","local-phase6-ticket-token").getBytes(StandardCharsets.UTF_8);}
    @GetMapping("/api/v1/organizer/events/{eventId}/ticket-types") List<TicketTypeResponse> list(@PathVariable UUID eventId,Authentication a){return service.list(eventId,Identity.user(a));}
    @PostMapping("/api/v1/organizer/events/{eventId}/ticket-types") @ResponseStatus(HttpStatus.CREATED) TicketTypeResponse create(@PathVariable UUID eventId,Authentication a,@RequestBody TicketTypeRequest r){return service.create(eventId,Identity.user(a),r);}
    @PutMapping("/api/v1/organizer/events/{eventId}/ticket-types/{id}") TicketTypeResponse update(@PathVariable UUID eventId,@PathVariable UUID id,Authentication a,@RequestBody TicketTypeUpdate r){return service.update(eventId,Identity.user(a),id,r);}
    @DeleteMapping("/api/v1/organizer/events/{eventId}/ticket-types/{id}") @ResponseStatus(HttpStatus.NO_CONTENT) void delete(@PathVariable UUID eventId,@PathVariable UUID id,Authentication a){service.delete(eventId,Identity.user(a),id);}
    @PostMapping("/api/v1/internal/ticket-types/quote") TicketQuoteResponse quote(@RequestHeader(value="X-Service-Token",required=false) String t,@RequestBody TicketQuoteRequest r){check(t);return service.quote(r);}
    @PostMapping("/api/v1/internal/tickets/issue") List<TicketItem> issue(@RequestHeader(value="X-Service-Token",required=false) String t,@RequestBody IssueTicketRequest r){check(t);return service.issue(r);}
    @PostMapping("/api/v1/internal/tickets/repair-issue") List<TicketItem> repairIssue(@RequestHeader(value="X-Service-Token",required=false) String t,@RequestBody RepairIssueRequest r){check(t);return service.repairIssue(r);}
    @PostMapping("/api/v1/internal/tickets/fulfillment-state") FulfillmentStateResponse fulfillment(@RequestHeader(value="X-Service-Token",required=false) String t,@RequestBody FulfillmentStateRequest r){check(t);return service.fulfillment(r);}
    @PostMapping("/api/v1/internal/tickets/{registrationId}/confirm") List<TicketItem> confirm(@RequestHeader(value="X-Service-Token",required=false) String t,@PathVariable UUID registrationId){check(t);return service.confirm(registrationId);}
    @GetMapping("/api/v1/internal/tickets") List<TicketItem> tickets(@RequestHeader(value="X-Service-Token",required=false) String t,@RequestParam UUID registrationId){check(t);return service.tickets(registrationId);}
    @PostMapping("/api/v1/tickets/check-in") TicketItem checkin(@RequestBody CheckinRequest r,Authentication a){return service.checkin(r,Identity.user(a));}
    @GetMapping("/api/v1/organizer/events/{eventId}/ticket-metrics") TicketMetricResponse ticketMetrics(@PathVariable UUID eventId,Authentication a){return service.metrics(eventId,Identity.user(a));}
    @GetMapping("/api/v1/organizer/events/{eventId}/ticket-report") TicketReportResponse report(@PathVariable UUID eventId,Authentication a){return service.report(eventId,Identity.user(a));}
    @PostMapping("/api/v1/internal/event-compatibility/events/{eventId}/ensure-default-ticket") List<TicketTypeResponse> ensure(@PathVariable UUID eventId,@RequestHeader(value="X-Service-Token",required=false) String t){check(t);return service.ensureDefault(eventId);}
    @GetMapping("/api/v1/internal/event-compatibility/events/{eventId}/ticket-types") List<TicketTypeResponse> compatibility(@PathVariable UUID eventId,@RequestHeader(value="X-Service-Token",required=false) String t){check(t);return service.list(eventId);}
    private void check(String actual){if(actual==null||!MessageDigest.isEqual(token,actual.getBytes(StandardCharsets.UTF_8)))throw new ResponseStatusException(HttpStatus.FORBIDDEN,"Invalid service credential");}
}
