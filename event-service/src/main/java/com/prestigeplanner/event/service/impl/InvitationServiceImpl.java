package com.prestigeplanner.event.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;

import com.prestigeplanner.event.config.CorrelationContext;
import com.prestigeplanner.event.dto.request.InvitationRequest;
import com.prestigeplanner.event.dto.response.InvitationResponse;
import com.prestigeplanner.event.entity.Event;
import com.prestigeplanner.event.entity.Invitation;
import com.prestigeplanner.event.entity.InvitationStatus;
import com.prestigeplanner.event.kafka.event.InvitationCreatedEvent;
import com.prestigeplanner.event.repository.EventRepository;
import com.prestigeplanner.event.repository.InvitationRepository;
import com.prestigeplanner.event.service.InvitationService;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Owns the invitation slice, against {@link InvitationRepository}, which returns {@link Invitation}.
 * The old path went through {@code EventRepositoryCustomImpl}, where rows were flattened into
 * {@code Map<String, Object>} by {@code invitationMap} and every field was hand-extracted again on
 * the way out - the {@code status} enum became a string, then a string again, with nothing making
 * the two agree.
 *
 * <p>{@code event_title} is the one field that is not a column on {@code invitations}: it is read
 * from the event on every response. The old read path resolved it in each of its three call sites
 * with a query of its own; here the event is loaded once and its title is passed to the mapper, so
 * a response can never pair one event's invitations with another event's title.
 *
 * <p>Two behaviours are deliberately preserved as-is:
 * <ul>
 *   <li>De-duplication compares the address exactly as written, so {@code Ada@Example.com} and
 *       {@code ada@example.com} are two different invitees. The set holds raw strings, no
 *       normalisation.
 *   <li>A repeat request for an address that already has an invitation returns nothing at all -
 *       silence, not an error - so the caller cannot tell it apart from a successful no-op.
 * </ul>
 *
 * <p>Nothing here validates the address format or its length. {@code @Email} on
 * {@link InvitationRequest} is enforced by the controller's {@code @Valid} and is web-layer only, so
 * a direct call writes {@code "not-an-email"} to the column and an over-long address surfaces as a
 * {@code DataIntegrityViolationException} - a 5xx, not a 400. Both are pinned by the
 * characterization tests.
 *
 * <p>{@code accept} emits nothing, unlike {@code create}: nothing downstream can react to an
 * invitation being accepted. Accepting twice is a no-op, so {@code responded_at} keeps the first
 * acceptance's value.
 */
@Service
public class InvitationServiceImpl implements InvitationService {

    private static final String EMAILS_REQUIRED = "At least one invitation email is required";
    private static final String EVENT_TOPIC = "prestige-planner.event.events.v1";

    private final InvitationRepository invitations;
    private final EventRepository events;
    private final ObjectMapper json;
    private final String frontendUrl;

    public InvitationServiceImpl(
            InvitationRepository invitations,
            EventRepository events,
            ObjectMapper json,
            @Value("${prestigeplanner.event.frontend-url:http://localhost:5173}") String frontendUrl) {
        this.invitations = invitations;
        this.events = events;
        this.json = json;
        this.frontendUrl = frontendUrl;
    }

    @Override
    public List<InvitationResponse> findByEvent(UUID eventId, UUID owner) {
        Event event = ownedEvent(eventId, owner);
        return invitations.findByEventIdOrderByCreatedAtDesc(eventId).stream()
                .map(invitation -> response(invitation, event.getTitle()))
                .toList();
    }

    @Override
    @Transactional
    public List<InvitationResponse> create(UUID eventId, UUID owner, InvitationRequest r) {
        // The owner check runs before the email check, so a foreign caller is told the event is
        // missing rather than being told how the payload is malformed.
        Event event = ownedEvent(eventId, owner);
        if (r.getEmails() == null || r.getEmails().isEmpty()) throw badRequest(EMAILS_REQUIRED);

        // Addresses already invited to this event, compared as written - see the class note.
        Set<String> existing = invitations.findByEventIdOrderByCreatedAtDesc(eventId).stream()
                .map(Invitation::getEmail)
                .collect(Collectors.toSet());

        List<InvitationResponse> created = new ArrayList<>();
        for (String email : r.getEmails()) {
            if (!existing.add(email)) continue;
            UUID id = UUID.randomUUID();
            invitations.insertInvitation(id, eventId, owner, email, UUID.randomUUID().toString());

            // Read the row back: sent_at and created_at are column defaults, so they exist only in
            // the stored row, and the envelope has to carry the token the row actually holds.
            Invitation stored = invitations.findById(id).orElseThrow();
            emit(
                    "invitation.created",
                    id,
                    new InvitationCreatedEvent(
                            id,
                            stored.getToken(),
                            new InvitationCreatedEvent.Invitee(stored.getEmail()),
                            new InvitationCreatedEvent.Organizer(owner),
                            new InvitationCreatedEvent.EventSnapshot(
                                    eventId,
                                    event.getTitle(),
                                    event.getStartDate(),
                                    event.getVenue(),
                                    event.getAddress()),
                            frontendUrl + "/invitations/" + stored.getToken()));
            created.add(response(stored, event.getTitle()));
        }
        return created;
    }

    @Override
    public InvitationResponse accept(String token) {
        Invitation invitation = invitations.findByToken(token)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Invitation not found"));
        // Already accepted is a no-op, so responded_at keeps the first acceptance's value.
        if (invitation.getStatus() != InvitationStatus.ACCEPTED)
            invitations.accept(invitation.getId());
        Invitation stored = invitations.findByToken(token).orElseThrow();
        return response(stored, eventTitle(stored.getEventId()));
    }

    /** The owner scope: an event that exists but belongs to someone else reads as missing. */
    private Event ownedEvent(UUID eventId, UUID owner) {
        return events.findByIdAndOrganizerId(eventId, owner)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Event not found with id: " + eventId));
    }

    /** Only for {@code accept}, which has no owner to check and so never loads the event itself. */
    private String eventTitle(UUID eventId) {
        return events.findById(eventId).map(Event::getTitle).orElse(null);
    }

    private static InvitationResponse response(Invitation i, String eventTitle) {
        InvitationResponse x = new InvitationResponse();
        x.setId(i.getId());
        x.setEventId(i.getEventId());
        x.setEventTitle(eventTitle);
        x.setEmail(i.getEmail());
        x.setToken(i.getToken());
        x.setStatus(i.getStatus() == null ? null : i.getStatus().name());
        x.setSentAt(i.getSentAt());
        x.setRespondedAt(i.getRespondedAt());
        x.setCreatedAt(i.getCreatedAt());
        return x;
    }

    /**
     * Deliberately duplicated from {@code EventManagementServiceImpl} and
     * {@code AdminEventServiceImpl}. The three copies must be collapsed into one publisher rather
     * than kept in step by hand - that is the remaining phase of this refactor, and until then a
     * change to the topic or the envelope has to be made in all three places.
     */
    private void emit(String type, UUID id, Object event) {
        events.outbox(
                UUID.randomUUID(),
                id,
                type,
                json.convertValue(event, Map.class),
                CorrelationContext.current(),
                EVENT_TOPIC);
    }

    private static ResponseStatusException badRequest(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
