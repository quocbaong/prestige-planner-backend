package com.prestigeplanner.event;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

final class EventDtos {
  private EventDtos() {}
  static class CreateEventRequest { @NotBlank public String title; @NotBlank public String description; public String shortDesc; @NotBlank public String venue; @NotBlank public String address; @NotBlank public String city; public String bannerUrl,thumbnailUrl,timezone; public String category; public Double latitude,longitude; @NotNull public Instant startDate; @NotNull public Instant endDate; public Instant registrationDeadline; @Positive public Integer maxAttendees; public List<String> tags; }
  static class UpdateEventRequest { public String title,description,shortDesc,venue,address,city,bannerUrl,thumbnailUrl,timezone,category; public Double latitude,longitude; public Instant startDate,endDate,registrationDeadline; public Integer maxAttendees; public List<String> tags; }
  static class PublishEventRequest { public String notes; }
  static class EventFilterRequest { public String search,category,status,city; public Instant startDateFrom,startDateTo; public Boolean isFeatured; }
  static class VenueRequest { public String name,address,city,imageUrl; @Positive public Integer capacity; }
  static class ScheduleRequest { public String title,description,speaker,location,icon; public Instant startTime,endTime; public Integer sortOrder; }
  static class TimelineRequest { public String title,description,status,assignee,priority; public Instant dueDate; @Min(0) @Max(100) public Integer progress; public Integer sortOrder; }
  static class InvitationRequest { @NotEmpty public List<@Email String> emails; }
  static class TemplateRequest { @NotBlank public String name; public String description,category,venue,address,city,bannerUrl; public List<String> tags; public JsonNode ticketTypes,schedules,timelines; }
  static class ReviewRequest { @NotNull public UUID eventId; @NotNull @DecimalMin("1.0") @DecimalMax("5.0") public BigDecimal rating; public String comment; }
  static class TicketTypeInfo { public UUID id; public String name,description; public BigDecimal price; public Integer totalQuantity,soldQuantity,maxPerOrder; public Boolean isActive; }
  static class PageResponse { public List<EventSummary> content; public int number,size,totalPages; public long totalElements; }
  static class EventSummary { public UUID id; public String title,slug,shortDesc,category,status,bannerUrl,thumbnailUrl,venue,city; public Boolean isApproved,isPendingApproval,isSalesActive; public Instant startDate,endDate,publishedAt,createdAt; public Integer currentAttendees,maxAttendees; public BigDecimal revenue; }
  static class EventResponse extends EventSummary { public UUID organizerId; public String organizerName,organizerEmail,description,address,timezone; public Double latitude,longitude; public Instant registrationDeadline,updatedAt; public Boolean isFeatured; public List<String> tags; public List<TicketTypeInfo> ticketTypes; }
  static class OrganizerInfo { public UUID id; public String email,fullName; }
  static class EventDetail extends EventResponse { public OrganizerInfo organizer; }
  static class ScheduleResponse { public UUID id,eventId; public String title,description,speaker,location,icon; public Instant startTime,endTime,createdAt,updatedAt; public Integer sortOrder; }
  static class TimelineResponse { public UUID id,eventId; public String title,description,status,assignee,priority; public Instant dueDate,createdAt,updatedAt; public Integer progress,sortOrder; }
  static class VenueResponse { public UUID id; public String name,address,city,imageUrl; public Integer capacity; public Instant createdAt,updatedAt; }
  static class InvitationResponse { public UUID id,eventId; public String eventTitle,email,token,status; public Instant sentAt,respondedAt,createdAt; }
  static class TemplateResponse { public UUID id; public String name,description,category,venue,address,city,bannerUrl; public List<String> tags; public JsonNode ticketTypes,schedules,timelines; public Instant createdAt; }
  static class ReviewResponse { public UUID id,eventId,userId; public String eventTitle,eventBannerUrl,userName,comment; public BigDecimal rating; public Instant createdAt; }
  static class MetricResponse { public UUID eventId; public long pageViews,ticketClicks,checkoutCount,completedCount,checkedInCount; }
  static class SettingResponse { public String settingKey,settingValue,valueType; public SettingResponse(){} public SettingResponse(String k,String v,String t){settingKey=k;settingValue=v;valueType=t;} }
  static class OwnershipSnapshot {
    public UUID eventId,organizerId;
    public String title,slug,description,shortDesc,category,status,venue,address,city,timezone;
    public Double latitude,longitude;
    public Instant startDate,endDate,registrationDeadline,publishedAt;
    public Integer maxAttendees,currentAttendees;
    public Boolean isApproved,isPendingApproval,isSalesActive,isFeatured;
    public List<String> tags;
  }
}
