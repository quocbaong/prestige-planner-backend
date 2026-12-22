package com.prestigeplanner.event.support;

import com.prestigeplanner.event.client.TicketCatalogPort;
import com.prestigeplanner.event.client.TicketCatalogSnapshot;
import com.prestigeplanner.event.dto.response.EventDetailResponse;
import com.prestigeplanner.event.dto.response.EventResponse;
import com.prestigeplanner.event.dto.response.EventSummaryResponse;
import com.prestigeplanner.event.dto.response.OnlineConfigResponse;
import com.prestigeplanner.event.dto.response.OrganizerResponse;
import com.prestigeplanner.event.dto.response.ScheduleResponse;
import com.prestigeplanner.event.dto.response.TicketTypeResponse;
import com.prestigeplanner.event.dto.response.TimelineResponse;
import com.prestigeplanner.event.entity.Event;
import com.prestigeplanner.event.entity.EventSchedule;
import com.prestigeplanner.event.entity.EventTicketTypeProjection;
import com.prestigeplanner.event.entity.EventTimeline;
import com.prestigeplanner.event.repository.EventOnlineConfigRepository;
import com.prestigeplanner.event.repository.EventRepository;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * The one place an {@link Event} becomes a response body.
 *
 * <p>This exists because the mapper family had grown copies. {@code EventApplicationService} held
 * one, {@code EventManagementServiceImpl} held another while the command half moved out, and
 * {@code AdminEventServiceImpl} was about to need a third - all three mapping the same row into the
 * same shape. Keeping them in step by hand is not a style question: a mapper that drifts makes
 * {@code POST /events} and {@code GET /events/{id}} answer differently for the same event, and the
 * fields most likely to drift silently are the ones nobody asserts on - the {@code tags} fallback
 * from null to an empty list, the {@code timezone} passthrough, the ticket totals.
 *
 * <p>It is a bean rather than a static helper because mapping needs two collaborators the callers
 * also have: the projections have to be refreshed from the live catalogue before they are read, and
 * the attendee total adds the accepted invitation count. Keeping those here is what lets every
 * caller be a one-liner.
 *
 * <p>Behaviours preserved as-is:
 * <ul>
 *   <li>{@code ticketTypes} refreshes the projection and swallows a failing catalogue read, so a
 *       ticket-service outage degrades to the stored projection instead of failing the request.
 *   <li>A null {@code tags} column becomes an empty list, never null.
 *   <li>{@code detail} sets an {@link OrganizerResponse} carrying only the id - the profile fields
 *       stay null on the public path.
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class EventResponseMapper {

    private final EventRepository events;
    private final TicketCatalogPort ticketCatalog;
    private final EventOnlineConfigRepository onlineConfigs;

    /** The full response: what the write paths and the admin listing return. */
    public EventResponse response(Event e) {
        EventResponse x = new EventResponse();
        copy(x, e);
        x.setOrganizerId(e.getOrganizerId());
        // The row carries no organizer profile, only the id - so the name and the e-mail are not
        // read here rather than being read and dropped.
        x.setOrganizerEmail(null);
        x.setOrganizerName(null);
        x.setDescription(e.getDescription());
        x.setAddress(e.getAddress());
        x.setLatitude(e.getLatitude());
        x.setLongitude(e.getLongitude());
        x.setRegistrationDeadline(e.getRegistrationDeadline());
        x.setUpdatedAt(e.getUpdatedAt());
        x.setIsFeatured(e.isFeatured());
        x.setTags(e.getTags() == null ? List.of() : e.getTags());
        x.setTimezone(e.getTimezone());
        x.setVenueId(e.getVenueId());
        x.setSeatMap(e.getSeatMapJson());
        x.setTicketTypes(ticketTypes(x.getId()));
        applyTicketTotals(x, x.getTicketTypes());

        onlineConfigs.findByEventId(e.getId()).ifPresent(cfg -> {
            x.setIsOnline(true);
            x.setOnlinePlatform(cfg.getPlatform());
            int minsBefore = cfg.getOpensMinutesBefore() != null ? cfg.getOpensMinutesBefore() : 30;
            x.setOnlineConfig(OnlineConfigResponse.builder()
                    .platform(cfg.getPlatform())
                    .meetingUrl(cfg.getMeetingUrl())
                    .meetingId(cfg.getMeetingId())
                    .passcode(cfg.getPasscode())
                    .accessInstructions(cfg.getAccessInstructions())
                    .opensMinutesBefore(minsBefore)
                    .opensAt(e.getStartDate() != null ? e.getStartDate().minusSeconds(minsBefore * 60L) : null)
                    .build());
        });

        return x;
    }

    /** The listing shape: no description, no address, no ticket rows. */
    public EventSummaryResponse summary(Event e) {
        EventSummaryResponse x = new EventSummaryResponse();
        copy(x, e);
        onlineConfigs.findByEventId(e.getId()).ifPresent(cfg -> {
            x.setIsOnline(true);
            x.setOnlinePlatform(cfg.getPlatform());
        });
        applyTicketTotals(x, ticketTypes(x.getId()));
        return x;
    }

    /** The public detail shape: the full response plus the child ticket rows and an organizer stub. */
    public EventDetailResponse detail(Event e) {
        EventDetailResponse x = new EventDetailResponse();
        EventResponse b = response(e);
        x.setId(b.getId());
        x.setTitle(b.getTitle());
        x.setSlug(b.getSlug());
        x.setDescription(b.getDescription());
        x.setShortDesc(b.getShortDesc());
        x.setCategory(b.getCategory());
        x.setStatus(b.getStatus());
        x.setIsApproved(b.getIsApproved());
        x.setIsPendingApproval(b.getIsPendingApproval());
        x.setIsSalesActive(b.getIsSalesActive());
        x.setBannerUrl(b.getBannerUrl());
        x.setThumbnailUrl(b.getThumbnailUrl());
        x.setVenue(b.getVenue());
        x.setAddress(b.getAddress());
        x.setCity(b.getCity());
        x.setLatitude(b.getLatitude());
        x.setLongitude(b.getLongitude());
        x.setTimezone(b.getTimezone());
        x.setStartDate(b.getStartDate());
        x.setEndDate(b.getEndDate());
        x.setRegistrationDeadline(b.getRegistrationDeadline());
        x.setMaxAttendees(b.getMaxAttendees());
        x.setCurrentAttendees(b.getCurrentAttendees());
        x.setIsFeatured(b.getIsFeatured());
        x.setTags(b.getTags());
        x.setPublishedAt(b.getPublishedAt());
        x.setCreatedAt(b.getCreatedAt());
        x.setUpdatedAt(b.getUpdatedAt());
        x.setTicketTypes(b.getTicketTypes());
        x.setRevenue(b.getRevenue());
        x.setIsOnline(b.getIsOnline());
        x.setEventFormat(b.getEventFormat());
        x.setOnlinePlatform(b.getOnlinePlatform());
        x.setHasSeatMap(b.getHasSeatMap());
        x.setVenueId(b.getVenueId());
        x.setSeatMap(b.getSeatMap());
        x.setOrganizer(new OrganizerResponse());
        x.getOrganizer().setId(e.getOrganizerId());
        return x;
    }

    public ScheduleResponse schedule(EventSchedule e) {
        ScheduleResponse x = new ScheduleResponse();
        x.setId(e.getId());
        x.setEventId(e.getEventId());
        x.setTitle(e.getTitle());
        x.setDescription(e.getDescription());
        x.setStartTime(e.getStartTime());
        x.setEndTime(e.getEndTime());
        x.setSpeaker(e.getSpeaker());
        x.setLocation(e.getLocation());
        x.setIcon(e.getIcon());
        x.setSortOrder(e.getSortOrder());
        x.setCreatedAt(e.getCreatedAt());
        x.setUpdatedAt(e.getUpdatedAt());
        return x;
    }

    public TimelineResponse timeline(EventTimeline e) {
        TimelineResponse x = new TimelineResponse();
        x.setId(e.getId());
        x.setEventId(e.getEventId());
        x.setTitle(e.getTitle());
        x.setDescription(e.getDescription());
        x.setDueDate(e.getDueDate());
        x.setStatus(e.getStatus());
        x.setAssignee(e.getAssignee());
        x.setPriority(e.getPriority());
        x.setProgress(e.getProgress());
        x.setSortOrder(e.getSortOrder());
        x.setCreatedAt(e.getCreatedAt());
        x.setUpdatedAt(e.getUpdatedAt());
        return x;
    }

    private static void copy(EventSummaryResponse x, Event e) {
        x.setId(e.getId());
        x.setTitle(e.getTitle());
        x.setSlug(e.getSlug());
        x.setShortDesc(e.getShortDescription());
        x.setCategory(e.getCategory() == null ? null : e.getCategory().name());
        x.setStatus(e.getStatus() == null ? null : e.getStatus().name());
        x.setIsApproved(e.isApproved());
        x.setIsPendingApproval(e.isPendingApproval());
        x.setIsSalesActive(e.isSalesActive());
        x.setBannerUrl(e.getBannerUrl());
        x.setThumbnailUrl(e.getThumbnailUrl());
        x.setVenue(e.getVenue());
        x.setCity(e.getCity());
        x.setStartDate(e.getStartDate());
        x.setEndDate(e.getEndDate());
        x.setCurrentAttendees(e.getCurrentAttendees());
        x.setMaxAttendees(e.getMaxAttendees());
        x.setPublishedAt(e.getPublishedAt());
        x.setCreatedAt(e.getCreatedAt());
        boolean isOnline = "ONLINE".equalsIgnoreCase(e.getEventFormat())
                || (e.getTags() != null && (e.getTags().contains("ONLINE") || e.getTags().contains("VIRTUAL")))
                || (e.getVenue() != null && e.getVenue().toLowerCase().contains("trực tuyến"))
                || (e.getCity() != null && "online".equalsIgnoreCase(e.getCity()));
        x.setIsOnline(isOnline);
        x.setEventFormat(isOnline ? "ONLINE" : "OFFLINE");
        x.setHasSeatMap(!isOnline && e.getSeatMapJson() != null && !e.getSeatMapJson().isNull());
        // Overwritten by applyTicketTotals; set here so a caller that never reaches that line still
        // sees a number rather than null.
        x.setRevenue(BigDecimal.ZERO);
    }

    private List<TicketTypeResponse> ticketTypes(UUID eventId) {
        try {
            List<TicketCatalogSnapshot> live = ticketCatalog.snapshots(eventId);
            // An empty reply is never a reason to wipe the projection. publish refuses to open
            // sales on an event with no ticket types, so a published event always has at least
            // one; an empty list here therefore means either a draft that has not been configured
            // yet, or a degraded read - while replaceTicketProjections() reads an empty list as
            // "delete every stored row". Refreshing with it let a plain event GET wipe the
            // projection, and with it the sale window and is_active flags bookingAvailability()
            // relies on.
            if (!live.isEmpty()) events.replaceTicketProjections(eventId, live);
        } catch (RuntimeException ex) {
            // Serving the stored projection is the intended fallback when ticket-service is
            // unreachable, but staying silent here hides genuine contract breakage - exactly
            // how the isActive/active mismatch went unnoticed.
            log.warn(
                    "Serving stored ticket projection for event {} because the live catalog read failed: {}",
                    eventId,
                    ex.toString());
        }
        return events.projections(eventId).stream().map(EventResponseMapper::ticket).toList();
    }

    private void applyTicketTotals(EventSummaryResponse event, List<TicketTypeResponse> tickets) {
        event.setTicketTypes(tickets != null ? tickets : List.of());
        if (tickets != null && !tickets.isEmpty()) {
            List<BigDecimal> validPrices = tickets.stream()
                    .map(TicketTypeResponse::getPrice)
                    .filter(Objects::nonNull)
                    .toList();
            if (!validPrices.isEmpty()) {
                event.setMinPrice(validPrices.stream().min(BigDecimal::compareTo).orElse(BigDecimal.ZERO));
                event.setMaxPrice(validPrices.stream().max(BigDecimal::compareTo).orElse(BigDecimal.ZERO));
            } else {
                event.setMinPrice(BigDecimal.ZERO);
                event.setMaxPrice(BigDecimal.ZERO);
            }
        } else {
            event.setMinPrice(null);
            event.setMaxPrice(null);
        }
        event.setCurrentAttendees(
                tickets == null ? events.acceptedInvitationCount(event.getId()) :
                tickets.stream()
                                .filter(t -> t.getSoldQuantity() != null)
                                .mapToInt(t -> t.getSoldQuantity())
                                .sum()
                        + events.acceptedInvitationCount(event.getId()));
        event.setRevenue(
                tickets == null ? BigDecimal.ZERO :
                tickets.stream()
                        .filter(t -> t.getPrice() != null && t.getSoldQuantity() != null)
                        .map(t -> t.getPrice().multiply(BigDecimal.valueOf(t.getSoldQuantity())))
                        .reduce(BigDecimal.ZERO, BigDecimal::add));
    }

    private static TicketTypeResponse ticket(EventTicketTypeProjection p) {
        TicketTypeResponse x = new TicketTypeResponse();
        x.setId(p.getId());
        x.setName(p.getName());
        x.setDescription(p.getDescription());
        x.setPrice(p.getPrice());
        x.setTotalQuantity(p.getTotalQuantity());
        x.setSoldQuantity(p.getSoldQuantity());
        x.setMaxPerOrder(p.getMaxPerOrder());
        x.setSaleStartDate(p.getSaleStartDate());
        x.setSaleEndDate(p.getSaleEndDate());
        x.setIsActive(p.isActive());
        return x;
    }
}
