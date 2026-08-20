package com.prestigeplanner.event;
import org.springframework.http.*; import org.springframework.security.core.Authentication; import org.springframework.web.bind.annotation.*; import java.util.*;
import jakarta.validation.Valid;
@RestController class EventAuxController {
 private final EventApplicationService s; EventAuxController(EventApplicationService s){this.s=s;}
 @GetMapping("/api/v1/organizer/events/{eventId}/invitations") List<EventDtos.InvitationResponse> invitations(Authentication a,@PathVariable UUID eventId){return s.invitations(eventId,Identity.user(a));}
 @PostMapping("/api/v1/organizer/events/{eventId}/invitations") ResponseEntity<List<EventDtos.InvitationResponse>> invite(Authentication a,@PathVariable UUID eventId,@Valid @RequestBody EventDtos.InvitationRequest r){return ResponseEntity.status(HttpStatus.CREATED).body(s.createInvitations(eventId,Identity.user(a),r));}
 @GetMapping("/api/v1/invitations/{token}/accept") EventDtos.InvitationResponse accept(@PathVariable String token){return s.accept(token);}
 @GetMapping("/api/v1/organizer/templates") List<EventDtos.TemplateResponse> templates(Authentication a){return s.templates(Identity.user(a));}
 @PostMapping("/api/v1/organizer/templates") ResponseEntity<EventDtos.TemplateResponse> template(Authentication a,@Valid @RequestBody EventDtos.TemplateRequest r){return ResponseEntity.status(HttpStatus.CREATED).body(s.createTemplate(Identity.user(a),r));}
 @GetMapping("/api/v1/attendee/reviews") List<EventDtos.ReviewResponse> reviews(Authentication a){return s.reviews(Identity.user(a));}
 @PostMapping("/api/v1/attendee/reviews") EventDtos.ReviewResponse review(Authentication a,@Valid @RequestBody EventDtos.ReviewRequest r){return s.review(Identity.user(a),r);}
 @GetMapping("/api/v1/attendee/reviews/events") List<EventDtos.ReviewResponse> eventReviews(@RequestParam UUID eventId){return s.eventReviews(eventId);}
 @GetMapping("/api/v1/admin/events") List<EventDtos.EventResponse> adminEvents(@RequestParam(required=false) String status){return s.adminEvents(status);}
 @PostMapping("/api/v1/admin/events/{id}/approve") ResponseEntity<Void> approve(@PathVariable UUID id){s.adminApprove(id);return ResponseEntity.ok().build();}
 @PostMapping("/api/v1/admin/events/{id}/suspend") ResponseEntity<Void> suspend(@PathVariable UUID id){s.adminSuspend(id);return ResponseEntity.ok().build();}
 @PostMapping("/api/v1/admin/events/bulk-approve") ResponseEntity<Void> bulkApprove(@RequestBody List<UUID> ids){s.adminBulk(ids,true);return ResponseEntity.ok().build();}
 @PostMapping("/api/v1/admin/events/bulk-suspend") ResponseEntity<Void> bulkSuspend(@RequestBody List<UUID> ids){s.adminBulk(ids,false);return ResponseEntity.ok().build();}
 @GetMapping("/api/v1/organizer/events/{eventId}/metrics") EventDtos.MetricResponse metric(Authentication a,@PathVariable UUID eventId){return s.metric(eventId,Identity.user(a));}
 @GetMapping("/api/v1/admin/settings/event") List<EventDtos.SettingResponse> settings(){return s.settings();}
 @PostMapping("/api/v1/admin/settings/event") ResponseEntity<Void> setting(Authentication a,@RequestBody EventDtos.SettingResponse r){s.setting(Identity.user(a),r.settingKey,r.settingValue,r.valueType);return ResponseEntity.ok().build();}
}
