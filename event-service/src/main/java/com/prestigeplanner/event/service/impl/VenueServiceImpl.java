package com.prestigeplanner.event.service.impl;

import com.prestigeplanner.event.dto.request.VenueRequest;
import com.prestigeplanner.event.dto.response.VenueResponse;
import com.prestigeplanner.event.entity.Venue;
import com.prestigeplanner.event.repository.VenueRepository;
import com.prestigeplanner.event.service.VenueService;

import static com.prestigeplanner.event.support.EventExceptions.bad;
import static com.prestigeplanner.event.support.EventExceptions.notFound;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Owns the venue slice outright. Every method here used to be a one-line hop into
 * {@code EventApplicationService}, which read the venue back through
 * {@code EventRepositoryCustomImpl.venueMap} as a {@code Map<String, Object>} - so each field was
 * hand-extracted by key, and a key renamed on either side of that round trip silently became null.
 * The typed repository was already in the module and already doing the reads; the slice just was
 * not talking to it.
 *
 * <p>Behaviour is unchanged, including where it is wrong: {@link #create} refuses blank identity
 * fields and a non-positive capacity, while {@link #update} checks nothing but existence and will
 * happily store values the create path rejects. That asymmetry was pinned by the characterization
 * tests before this move and is deliberately carried over rather than quietly corrected.
 */
@Service
@RequiredArgsConstructor
public class VenueServiceImpl implements VenueService {

    private static final String REQUIRED = "Venue name, address, city and positive capacity are required";

    /** The typed repository: it returns {@link Venue}, so nothing between the row and the response is a keyed lookup. */
    private final VenueRepository venues;

    @Override
    public List<VenueResponse> findAll(UUID owner) {
        return venues.findByOrganizerIdOrderByNameAsc(owner).stream().map(VenueServiceImpl::response).toList();
    }

    @Override
    public VenueResponse create(UUID owner, VenueRequest r) {
        if (blank(r.getName())
                || blank(r.getAddress())
                || blank(r.getCity())
                || r.getCapacity() == null
                || r.getCapacity() <= 0)
            throw bad(REQUIRED);

        // The guard above ran first, so a rejected create leaves no row behind.
        Instant now = Instant.now();
        UUID id = UUID.randomUUID();
        venues.save(Venue.builder()
                .id(id)
                .organizerId(owner)
                .name(r.getName())
                .address(r.getAddress())
                .city(r.getCity())
                .capacity(r.getCapacity())
                .imageUrl(r.getImageUrl())
                .blueprintUrl(r.getBlueprintUrl())
                .seatMapJson(r.getSeatMap())
                .createdAt(now)
                .updatedAt(now)
                .build());

        // Read it back instead of mapping what save() returned. The returned entity still carries
        // the nanosecond Instant.now() gave it, while timestamptz keeps microseconds and rounds -
        // so reporting it would hand the caller a createdAt the database never held, and create()
        // and update() would disagree about the same row's timestamp. The extra read is the reason
        // the response reports stored state, not intended state.
        return response(venues.findByIdAndOrganizerId(id, owner).orElseThrow(() -> notFound("Venue", id)));
    }

    @Override
    public VenueResponse update(UUID id, UUID owner, VenueRequest r) {
        Venue venue = venues.findByIdAndOrganizerId(id, owner).orElseThrow(() -> notFound("Venue", id));

        // Null means "leave unchanged", so a PATCH writes only the fields it was given. No guard
        // here by design - see the class note.
        if (r.getName() != null) venue.setName(r.getName());
        if (r.getAddress() != null) venue.setAddress(r.getAddress());
        if (r.getCity() != null) venue.setCity(r.getCity());
        if (r.getCapacity() != null) venue.setCapacity(r.getCapacity());
        if (r.getImageUrl() != null) venue.setImageUrl(r.getImageUrl());
        if (r.getBlueprintUrl() != null) venue.setBlueprintUrl(r.getBlueprintUrl());
        if (r.getSeatMap() != null) venue.setSeatMapJson(r.getSeatMap());
        venue.setUpdatedAt(Instant.now());
        venues.save(venue);

        // Stored state, not the in-memory entity - same reason as create().
        return response(venues.findByIdAndOrganizerId(id, owner).orElseThrow(() -> notFound("Venue", id)));
    }

    @Override
    public void delete(UUID id, UUID owner) {
        // Scoped to the owner, so a stranger's id is indistinguishable from an id that never existed.
        venues.delete(venues.findByIdAndOrganizerId(id, owner).orElseThrow(() -> notFound("Venue", id)));
    }

    /**
     * The mapping the old {@code venue(Map)} mapper performed, now against the entity - same fields,
     * same order, same {@code Integer} boxing of the primitive capacity.
     */
    private static VenueResponse response(Venue v) {
        VenueResponse x = new VenueResponse();
        x.setId(v.getId());
        x.setName(v.getName());
        x.setAddress(v.getAddress());
        x.setCity(v.getCity());
        x.setCapacity(v.getCapacity());
        x.setImageUrl(v.getImageUrl());
        x.setBlueprintUrl(v.getBlueprintUrl());
        x.setSeatMap(v.getSeatMapJson());
        x.setCreatedAt(v.getCreatedAt());
        x.setUpdatedAt(v.getUpdatedAt());
        return x;
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
