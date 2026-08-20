package com.eventhub.service;

import com.eventhub.domain.entity.Event;
import com.eventhub.domain.entity.User;
import com.eventhub.domain.enums.EventCategory;
import com.eventhub.domain.enums.EventStatus;
import com.eventhub.exception.ResourceNotFoundException;
import com.eventhub.repository.EventRepository;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class EventShadowService {
    private final EventRepository eventRepository;
    private final EntityManager entityManager;
    private final RestClient.Builder restClientBuilder;

    @Value("${event.service-url:http://localhost:8083}") private String eventServiceUrl;
    @Value("${event.compatibility-token:local-phase5-compatibility-token}") private String serviceToken;

    @Transactional
    public Event ensure(UUID eventId,UUID organizerId) {
        return eventRepository.findById(eventId).map(existing -> {
            if(!existing.getOrganizer().getId().equals(organizerId))throw notFound(eventId);
            return existing;
        }).orElseGet(() -> createShadow(load(eventId),organizerId));
    }

    private EventSnapshot load(UUID eventId) {
        try {
            EventSnapshot snapshot=restClientBuilder.baseUrl(eventServiceUrl).build().get()
                    .uri("/api/v1/internal/events/{eventId}/ownership",eventId)
                    .header("X-Service-Token",serviceToken)
                    .retrieve().body(EventSnapshot.class);
            if(snapshot==null)throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,"Event Service returned no ownership snapshot");
            return snapshot;
        } catch(RestClientException ex) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"Event ownership validation is unavailable",ex);
        }
    }

    private Event createShadow(EventSnapshot s,UUID expectedOrganizerId) {
        if(!expectedOrganizerId.equals(s.organizerId()))throw notFound(s.eventId());
        User organizer=entityManager.getReference(User.class,s.organizerId());
        Event event=Event.builder().id(s.eventId()).organizer(organizer).title(s.title()).slug(s.slug())
                .description(s.description()).shortDesc(s.shortDesc()).category(category(s.category()))
                .status(status(s.status())).isApproved(s.isApproved()).isPendingApproval(s.isPendingApproval())
                .isSalesActive(s.isSalesActive()).venue(s.venue()).address(s.address()).city(s.city())
                .latitude(s.latitude()).longitude(s.longitude()).timezone(s.timezone()==null?"UTC":s.timezone())
                .startDate(s.startDate()).endDate(s.endDate()).registrationDeadline(s.registrationDeadline())
                .maxAttendees(s.maxAttendees()).currentAttendees(s.currentAttendees()==null?0:s.currentAttendees())
                .isFeatured(Boolean.TRUE.equals(s.isFeatured())).tags(s.tags()==null?List.of():s.tags())
                .publishedAt(s.publishedAt()).build();
        return eventRepository.saveAndFlush(event);
    }

    private static EventCategory category(String value){return value==null?EventCategory.OTHER:EventCategory.valueOf(value);}
    private static EventStatus status(String value){return value==null?EventStatus.DRAFT:EventStatus.valueOf(value);}
    private static ResourceNotFoundException notFound(UUID id){return new ResourceNotFoundException("Event not found with id: "+id);}

    public record EventSnapshot(UUID eventId,UUID organizerId,String title,String slug,String description,
            String shortDesc,String category,String status,String venue,String address,String city,String timezone,
            Double latitude,Double longitude,Instant startDate,Instant endDate,Instant registrationDeadline,
            Instant publishedAt,Integer maxAttendees,Integer currentAttendees,Boolean isApproved,
            Boolean isPendingApproval,Boolean isSalesActive,Boolean isFeatured,List<String> tags) {}
}
