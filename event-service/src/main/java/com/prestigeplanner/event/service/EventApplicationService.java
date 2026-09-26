package com.prestigeplanner.event.service;

import com.prestigeplanner.event.client.TicketCatalogPort;
import com.prestigeplanner.event.client.TicketCatalogSnapshot;
import com.prestigeplanner.event.dto.request.*;
import com.prestigeplanner.event.dto.response.*;
import com.prestigeplanner.event.entity.Event;
import com.prestigeplanner.event.entity.EventSchedule;
import com.prestigeplanner.event.entity.EventTicketTypeProjection;
import com.prestigeplanner.event.entity.EventTimeline;
import com.prestigeplanner.event.repository.EventRepository;
import lombok.extern.slf4j.Slf4j;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;

/**
 * What is left of the god-class: the query half of the event slice - the three public listings,
 * the public detail, and the two child listings - plus the {@code adminEvents} read that
 * {@code AdminEventServiceImpl} delegates to.
 *
 * <p>Every command moved out (see {@code EventManagementServiceImpl}), taking with it the
 * {@code Map}-shaped guards and the {@code emit} call. What remains reads through typed repository
 * methods and maps {@link Event} entities, so the silent-drop hazard is gone from both halves of
 * this file's life: there is no key left to rename.
 *
 * <p>Two mapping quirks are preserved because tests pin them:
 * <ul>
 *   <li>{@code publicEvents} MUTATES the filter it is handed - forcing {@code status=PUBLISHED} and
 *       {@code endDateFrom=now}. A caller that reuses its request object sees it changed.
 *   <li>{@code publicPage} slices in memory: every page reads the whole published set, and
 *       {@code page}/{@code size} are clamped rather than rejected.
 * </ul>
 *
 * <p>Still to come: the six public reads and this file's mappers move into
 * {@code EventQueryServiceImpl}, which collapses the {@code response} mapper that now exists in two
 * copies. Until then this class stays a Spring bean and the two callers above keep delegating.
 */
@Slf4j
@Service
public class EventApplicationService {
    private final EventRepository repo;
    private final TicketCatalogPort ticketCatalog;

    public EventApplicationService(EventRepository repo, TicketCatalogPort ticketCatalog) {
        this.repo = repo;
        this.ticketCatalog = ticketCatalog;
    }

    public List<EventSummaryResponse> publicEvents(EventFilterRequest f) {
        if (f == null) f = new EventFilterRequest();
        f.setStatus("PUBLISHED");
        f.setEndDateFrom(Instant.now());
        return repo.events(null, null, f).stream().map(this::summary).toList();
    }

    public EventPageResponse publicPage(EventFilterRequest f, int page, int size) {
        List<EventSummaryResponse> all = publicEvents(f);
        int from = Math.max(0, page) * Math.max(1, size),
                to = Math.min(all.size(), from + Math.max(1, size));
        EventPageResponse p = new EventPageResponse();
        p.setContent(from >= all.size() ? List.of() : all.subList(from, to));
        p.setNumber(Math.max(0, page));
        p.setSize(Math.max(1, size));
        p.setTotalElements(all.size());
        p.setTotalPages((int) Math.ceil(all.size() / (double) p.getSize()));
        return p;
    }

    public List<EventSummaryResponse> featured() {
        EventFilterRequest f = new EventFilterRequest();
        f.setStatus("PUBLISHED");
        f.setIsFeatured(true);
        return publicEvents(f).stream().limit(2).toList();
    }

    public List<EventSummaryResponse> upcoming() {
        EventFilterRequest f = new EventFilterRequest();
        f.setStatus("PUBLISHED");
        return repo.events(null, null, f).stream()
                .sorted(Comparator.comparing(Event::getStartDate))
                .limit(10)
                .map(this::summary)
                .toList();
    }

    public EventDetailResponse publicDetail(String slug) {
        return detail(
                repo.bySlug(slug)
                        .orElseThrow(
                                () ->
                                        new ResponseStatusException(
                                                HttpStatus.NOT_FOUND,
                                                "Event not found with slug: " + slug)));
    }

    public List<ScheduleResponse> schedules(UUID id) {
        ensurePublicEvent(id);
        return repo.schedules(id).stream().map(this::schedule).toList();
    }

    public List<TimelineResponse> timelines(UUID id) {
        ensurePublicEvent(id);
        return repo.timelines(id).stream().map(this::timeline).toList();
    }

    public List<EventResponse> adminEvents(String status) {
        repo.completeElapsedEvents(Instant.now());
        return repo.adminEvents(status).stream().map(this::response).toList();
    }

    private void ensurePublicEvent(UUID id) {
        if (repo.publicById(id).isEmpty())
            throw new ResponseStatusException(
                    HttpStatus.NOT_FOUND, "Published event not found with id: " + id);
    }

    private EventResponse response(Event e) {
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
        x.setTicketTypes(ticketTypes(x.getId()));
        applyTicketTotals(x, x.getTicketTypes());
        return x;
    }

    private TicketTypeResponse ticket(EventTicketTypeProjection p) {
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

    private EventDetailResponse detail(Event e) {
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
        // The organizer of a public event is an id and nothing else - the profile fields of
        // OrganizerResponse stay null on this path.
        x.setOrganizer(new OrganizerResponse());
        x.getOrganizer().setId(e.getOrganizerId());
        return x;
    }

    private EventSummaryResponse summary(Event e) {
        EventSummaryResponse x = new EventSummaryResponse();
        copy(x, e);
        applyTicketTotals(x, ticketTypes(x.getId()));
        return x;
    }

    private void copy(EventSummaryResponse x, Event e) {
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
        // Overwritten by applyTicketTotals; set here so a caller that never reaches that line still
        // sees a number rather than null.
        x.setRevenue(BigDecimal.ZERO);
    }

    private List<TicketTypeResponse> ticketTypes(UUID eventId) {
        try {
            List<TicketCatalogSnapshot> live = ticketCatalog.snapshots(eventId);
            // An empty reply is a degraded read, not a catalogue. ticket-service seeds a
            // "Standard" type for every event, so a published event never legitimately has
            // none - while replaceTicketProjections() reads an empty list as "delete every
            // stored row". Refreshing with it let a plain event GET wipe the projection, and
            // with it the sale window and is_active flags bookingAvailability() relies on.
            if (!live.isEmpty()) repo.replaceTicketProjections(eventId, live);
        } catch (RuntimeException ex) {
            // Serving the stored projection is the intended fallback when ticket-service is
            // unreachable, but staying silent here hides genuine contract breakage - exactly
            // how the isActive/active mismatch went unnoticed.
            log.warn(
                    "Serving stored ticket projection for event {} because the live catalog read failed: {}",
                    eventId,
                    ex.toString());
        }
        return repo.projections(eventId).stream().map(this::ticket).toList();
    }

    private void applyTicketTotals(EventSummaryResponse event, List<TicketTypeResponse> tickets) {
        event.setCurrentAttendees(
                tickets.stream()
                                .filter(t -> t.getSoldQuantity() != null)
                                .mapToInt(t -> t.getSoldQuantity())
                                .sum()
                        + repo.acceptedInvitationCount(event.getId()));
        event.setRevenue(
                tickets.stream()
                        .filter(t -> t.getPrice() != null && t.getSoldQuantity() != null)
                        .map(t -> t.getPrice().multiply(BigDecimal.valueOf(t.getSoldQuantity())))
                        .reduce(BigDecimal.ZERO, BigDecimal::add));
    }

    private ScheduleResponse schedule(EventSchedule e) {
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

    private TimelineResponse timeline(EventTimeline e) {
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
}
