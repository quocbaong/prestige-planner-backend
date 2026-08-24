package com.prestigeplanner.order;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import java.util.*;

@RestController
@ConditionalOnProperty(name="prestigeplanner.order.persistence-enabled", havingValue="true")
class OrderController {
    private final OrderApplicationService service;
    OrderController(OrderApplicationService service){this.service=service;}
    @PostMapping("/api/v1/events/{eventId}/registrations/register") @ResponseStatus(HttpStatus.CREATED) RegistrationDetailResponse register(@PathVariable UUID eventId,Authentication a,@RequestHeader(value="Idempotency-Key",required=false) String idempotencyKey,@RequestBody RegisterEventRequest r){if(idempotencyKey==null||idempotencyKey.isBlank())return service.register(eventId,Identity.user(a),Identity.name(a),Identity.email(a),r);return service.register(eventId,Identity.user(a),Identity.name(a),Identity.email(a),idempotencyKey,r);}
    @PostMapping("/api/v1/events/{eventId}/registrations/{registrationId}/confirm") RegistrationDetailResponse confirm(@PathVariable UUID eventId,@PathVariable UUID registrationId,Authentication a){return service.confirm(eventId,registrationId,Identity.user(a));}
    @GetMapping("/api/v1/attendee/registrations") List<RegistrationDetailResponse> mine(Authentication a){return service.mine(Identity.user(a));}
    @GetMapping("/api/v1/organizer/events/{eventId}/registrations") List<RegistrationResponse> registrations(@PathVariable UUID eventId,Authentication a){return service.eventRegistrations(eventId,Identity.user(a));}
    @GetMapping("/api/v1/organizer/events/{eventId}/registrations/{registrationId}") RegistrationDetailResponse detail(@PathVariable UUID eventId,@PathVariable UUID registrationId,Authentication a){return service.eventDetail(eventId,registrationId,Identity.user(a));}
    @GetMapping("/api/v1/organizer/events/{eventId}/order-metrics") OrderMetricsResponse metrics(@PathVariable UUID eventId,Authentication a){return service.metrics(eventId,Identity.user(a));}
    @GetMapping("/api/v1/organizer/events/{eventId}/order-report") OrderReportResponse report(@PathVariable UUID eventId,Authentication a){return service.report(eventId,Identity.user(a));}
}