package com.prestigeplanner.event;
import org.springframework.http.*; import org.springframework.security.core.Authentication; import org.springframework.web.bind.annotation.*; import java.util.*;
import jakarta.validation.Valid;
@RestController class EventController {
 private final EventApplicationService s; EventController(EventApplicationService s){this.s=s;}
 @GetMapping("/api/v1/events") EventDtos.PageResponse events(EventDtos.EventFilterRequest f,@RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="20") int size){return s.publicPage(f,page,size);}
 @GetMapping("/api/v1/events/featured") List<EventDtos.EventSummary> featured(){return s.featured();}
 @GetMapping("/api/v1/events/upcoming") List<EventDtos.EventSummary> upcoming(){return s.upcoming();}
 @GetMapping("/api/v1/events/{slug}") EventDtos.EventDetail detail(@PathVariable String slug){return s.publicDetail(slug);}
 @GetMapping("/api/v1/events/{id}/schedules") List<EventDtos.ScheduleResponse> publicSchedules(@PathVariable UUID id){return s.schedules(id);}
 @GetMapping("/api/v1/events/{id}/timeline") List<EventDtos.TimelineResponse> publicTimeline(@PathVariable UUID id){return s.timelines(id);}
 @PostMapping("/api/v1/organizer/events") ResponseEntity<EventDtos.EventResponse> create(Authentication a,@Valid @RequestBody EventDtos.CreateEventRequest r){return ResponseEntity.status(HttpStatus.CREATED).body(s.create(Identity.user(a),r));}
 @GetMapping("/api/v1/organizer/events") List<EventDtos.EventSummary> mine(Authentication a){return s.ownerEvents(Identity.user(a));}
 @GetMapping("/api/v1/organizer/events/{id}") EventDtos.EventResponse one(Authentication a,@PathVariable UUID id){return s.ownerEvent(id,Identity.user(a));}
 @PutMapping("/api/v1/organizer/events/{id}") EventDtos.EventResponse update(Authentication a,@PathVariable UUID id,@RequestBody EventDtos.UpdateEventRequest r){return s.update(id,Identity.user(a),r);}
 @DeleteMapping("/api/v1/organizer/events/{id}") ResponseEntity<Void> delete(Authentication a,@PathVariable UUID id){s.delete(id,Identity.user(a));return ResponseEntity.noContent().build();}
 @PatchMapping("/api/v1/organizer/events/{id}/publish") EventDtos.EventResponse publish(Authentication a,@PathVariable UUID id,@RequestBody(required=false) EventDtos.PublishEventRequest r){return s.publish(id,Identity.user(a));}
 @PatchMapping("/api/v1/organizer/events/{id}/submit-approval") EventDtos.EventResponse submit(Authentication a,@PathVariable UUID id){return s.submit(id,Identity.user(a));}
 @PatchMapping("/api/v1/organizer/events/{id}/toggle-sales") EventDtos.EventResponse toggle(Authentication a,@PathVariable UUID id){return s.toggleSales(id,Identity.user(a));}
 @GetMapping("/api/v1/organizer/venues") List<EventDtos.VenueResponse> venues(Authentication a){return s.venues(Identity.user(a));}
 @PostMapping("/api/v1/organizer/venues") ResponseEntity<EventDtos.VenueResponse> venueCreate(Authentication a,@Valid @RequestBody EventDtos.VenueRequest r){return ResponseEntity.status(HttpStatus.CREATED).body(s.createVenue(Identity.user(a),r));}
 @PutMapping("/api/v1/organizer/venues/{id}") EventDtos.VenueResponse venueUpdate(Authentication a,@PathVariable UUID id,@RequestBody EventDtos.VenueRequest r){return s.updateVenue(id,Identity.user(a),r);}
 @DeleteMapping("/api/v1/organizer/venues/{id}") ResponseEntity<Void> venueDelete(Authentication a,@PathVariable UUID id){s.deleteVenue(id,Identity.user(a));return ResponseEntity.noContent().build();}
 @GetMapping("/api/v1/organizer/events/{eventId}/schedules") List<EventDtos.ScheduleResponse> schedules(Authentication a,@PathVariable UUID eventId){return s.ownerSchedules(eventId,Identity.user(a));}
 @PostMapping("/api/v1/organizer/events/{eventId}/schedules") ResponseEntity<EventDtos.ScheduleResponse> scheduleCreate(Authentication a,@PathVariable UUID eventId,@Valid @RequestBody EventDtos.ScheduleRequest r){return ResponseEntity.status(HttpStatus.CREATED).body(s.createSchedule(eventId,Identity.user(a),r));}
 @PutMapping("/api/v1/organizer/events/{eventId}/schedules/{id}") EventDtos.ScheduleResponse scheduleUpdate(Authentication a,@PathVariable UUID eventId,@PathVariable UUID id,@RequestBody EventDtos.ScheduleRequest r){return s.updateSchedule(eventId,id,Identity.user(a),r);}
 @DeleteMapping("/api/v1/organizer/events/{eventId}/schedules/{id}") ResponseEntity<Void> scheduleDelete(Authentication a,@PathVariable UUID eventId,@PathVariable UUID id){s.deleteSchedule(eventId,id,Identity.user(a));return ResponseEntity.noContent().build();}
 @GetMapping("/api/v1/organizer/events/{eventId}/timelines") List<EventDtos.TimelineResponse> timelines(Authentication a,@PathVariable UUID eventId){return s.organizerTimelines(eventId,Identity.user(a));}
 @PostMapping("/api/v1/organizer/events/{eventId}/timelines") ResponseEntity<EventDtos.TimelineResponse> timelineCreate(Authentication a,@PathVariable UUID eventId,@Valid @RequestBody EventDtos.TimelineRequest r){return ResponseEntity.status(HttpStatus.CREATED).body(s.createTimeline(eventId,Identity.user(a),r));}
 @PutMapping("/api/v1/organizer/events/{eventId}/timelines/{id}") EventDtos.TimelineResponse timelineUpdate(Authentication a,@PathVariable UUID eventId,@PathVariable UUID id,@RequestBody EventDtos.TimelineRequest r){return s.updateTimeline(eventId,id,Identity.user(a),r);}
 @DeleteMapping("/api/v1/organizer/events/{eventId}/timelines/{id}") ResponseEntity<Void> timelineDelete(Authentication a,@PathVariable UUID eventId,@PathVariable UUID id){s.deleteTimeline(eventId,id,Identity.user(a));return ResponseEntity.noContent().build();}
}
