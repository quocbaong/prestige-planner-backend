package com.prestigeplanner.event.controller;

import com.prestigeplanner.event.dto.response.*;
import com.prestigeplanner.event.entity.Event;
import com.prestigeplanner.event.repository.EventOnlineConfigRepository;
import com.prestigeplanner.event.repository.EventRepository;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/**
 * The service-to-service ownership probe. Answers the same JSON as before: the repository now hands
 * back an {@link Event}, so the twenty-odd fields are read off the entity instead of being
 * hand-extracted from a {@code Map} - which is where a renamed key used to become a silent null in
 * another service's authorization check.
 *
 * <p>{@code category} and {@code status} are still reported as their enum labels, so the wire
 * contract is unchanged.
 */
@RestController
@RequestMapping("/api/v1/internal/events")
public class EventInternalController {
    private final EventRepository repository;
    private final EventOnlineConfigRepository onlineConfigs;
    private final byte[] expectedToken;

    EventInternalController(
            EventRepository repository,
            EventOnlineConfigRepository onlineConfigs,
            @Value("${prestigeplanner.event.compatibility-token}") String expectedToken) {
        this.repository = repository;
        this.onlineConfigs = onlineConfigs;
        this.expectedToken = expectedToken.getBytes(StandardCharsets.UTF_8);
    }

    @GetMapping("/{eventId}/ownership")
    EventOwnershipResponse ownership(
            @PathVariable UUID eventId, @RequestHeader("X-Service-Token") String token) {
        if (token == null
                || !MessageDigest.isEqual(expectedToken, token.getBytes(StandardCharsets.UTF_8))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Invalid service credential");
        }
        Event e =
                repository
                        .byId(eventId)
                        .orElseThrow(
                                () ->
                                        new ResponseStatusException(
                                                HttpStatus.NOT_FOUND,
                                                "Event not found with id: " + eventId));
        EventOwnershipResponse x = new EventOwnershipResponse();
        x.setEventId(eventId);
        x.setOrganizerId(e.getOrganizerId());
        x.setTitle(e.getTitle());
        x.setSlug(e.getSlug());
        x.setDescription(e.getDescription());
        x.setShortDesc(e.getShortDescription());
        x.setCategory(e.getCategory() == null ? null : e.getCategory().name());
        x.setStatus(e.getStatus() == null ? null : e.getStatus().name());
        x.setVenue(e.getVenue());
        x.setAddress(e.getAddress());
        x.setCity(e.getCity());
        x.setTimezone(e.getTimezone());
        x.setBannerUrl(e.getBannerUrl() != null && !e.getBannerUrl().isBlank() ? e.getBannerUrl() : e.getThumbnailUrl());
        x.setThumbnailUrl(e.getThumbnailUrl() != null && !e.getThumbnailUrl().isBlank() ? e.getThumbnailUrl() : e.getBannerUrl());
        x.setLatitude(e.getLatitude());
        x.setLongitude(e.getLongitude());
        x.setStartDate(e.getStartDate());
        x.setEndDate(e.getEndDate());
        boolean isOnline = "ONLINE".equalsIgnoreCase(e.getEventFormat())
                || onlineConfigs.findByEventId(eventId).isPresent()
                || (e.getTags() != null && (e.getTags().contains("ONLINE") || e.getTags().contains("VIRTUAL")));
        x.setIsOnline(isOnline);
        x.setVenueId(e.getVenueId());
        x.setSeatMap(isOnline ? null : e.getSeatMapJson());
        x.setRegistrationDeadline(e.getRegistrationDeadline());
        x.setPublishedAt(e.getPublishedAt());
        x.setMaxAttendees(e.getMaxAttendees());
        x.setCurrentAttendees(e.getCurrentAttendees());
        x.setIsApproved(e.isApproved());
        x.setIsPendingApproval(e.isPendingApproval());
        x.setIsSalesActive(e.isSalesActive());
        x.setIsFeatured(e.isFeatured());
        x.setTags(e.getTags() == null ? List.of() : e.getTags());
        return x;
    }
}
