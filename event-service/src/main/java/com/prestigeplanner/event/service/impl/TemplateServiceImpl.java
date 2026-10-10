package com.prestigeplanner.event.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.prestigeplanner.event.dto.request.TemplateRequest;
import com.prestigeplanner.event.dto.response.TemplateResponse;
import com.prestigeplanner.event.entity.EventTemplate;
import com.prestigeplanner.event.repository.TemplateRepository;
import com.prestigeplanner.event.service.TemplateService;

import lombok.RequiredArgsConstructor;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.UUID;

/**
 * Owns the template slice outright, against {@link TemplateRepository}, which returns
 * {@link EventTemplate}. The old path went through {@code EventRepositoryCustomImpl} instead: reads
 * arrived as {@code Map<String, Object>} flattened by {@code templateMap} and were re-assembled by
 * hand, and a create found its own row by loading every template the owner had and scanning that
 * list for a matching {@code id} key.
 *
 * <p>That scan was the sharp end of the map round trip. The {@code orElseThrow()} at the end of it
 * sat inside a blanket {@code catch (Exception e)} that answers "Invalid template payload" with a
 * 400 - so a key renamed on either side of the round trip would have reported a client error for a
 * fault that was entirely the server's. Reading the row back by id removes the lookup, and with it
 * the failure mode.
 *
 * <p>Validation is unchanged, which is to say there is none: nothing here checks the payload, and
 * every rejection comes from a database constraint - a NOT NULL name, the 300-character limit, or
 * an {@code event_category} label that is not exact and upper-case. That was pinned by the
 * characterization tests before this move and is deliberately carried over.
 */
@Service
@RequiredArgsConstructor
public class TemplateServiceImpl implements TemplateService {

    private static final String INVALID = "Invalid template payload";

    private final TemplateRepository templates;

    @Override
    public List<TemplateResponse> findAll(UUID owner) {
        return templates.findByOrganizerIdOrderByCreatedAtDesc(owner).stream()
                .map(TemplateServiceImpl::response)
                .toList();
    }

    @Override
    public TemplateResponse create(UUID owner, TemplateRequest r) {
        try {
            UUID id = UUID.randomUUID();
            templates.insertTemplate(
                    id,
                    owner,
                    r.getName(),
                    r.getDescription(),
                    r.getCategory(),
                    r.getVenue(),
                    r.getAddress(),
                    r.getCity(),
                    r.getBannerUrl(),
                    pgArray(r.getTags()),
                    json(r.getTicketTypes()),
                    json(r.getSchedules()),
                    json(r.getTimelines()));

            // Read the row back rather than trusting what was sent: the insert takes created_at from
            // the database's now(), so the stored row - not the request - is what the caller is told
            // about. If the row is missing the read throws inside the try, which is the same 400 the
            // old in-memory scan produced when it could not find the id.
            return response(templates.findById(id).orElseThrow());
        } catch (Exception e) {
            // Deliberately blanket, as before: every failure in here is a payload the database
            // refused, and the constraint text is not the caller's business. It does mean a failure
            // that is NOT the caller's fault is also reported as 400 - which is why the read-back
            // above no longer depends on a keyed lookup that could fail for a server-side reason.
            throw badRequest(INVALID);
        }
    }

    /**
     * The mapping the old {@code template(Map)} mapper performed, now against the entity. The three
     * json columns need no parsing here: Hibernate maps jsonb straight to {@link JsonNode}, where the
     * old path re-serialised the node and parsed it again under a {@code catch} that swallowed
     * anything malformed into a null.
     */
    private static TemplateResponse response(EventTemplate t) {
        TemplateResponse x = new TemplateResponse();
        x.setId(t.getId());
        x.setName(t.getName());
        x.setDescription(t.getDescription());
        x.setCategory(t.getCategory() == null ? null : t.getCategory().name());
        x.setVenue(t.getVenue());
        x.setAddress(t.getAddress());
        x.setCity(t.getCity());
        x.setBannerUrl(t.getBannerUrl());
        // Never null: the insert always writes a literal ('{}' when the request carried no tags) and
        // the column defaults to '{}', which is what the old mapper's String[0] fallback protected.
        x.setTags(t.getTags() == null ? List.of() : t.getTags());
        x.setTicketTypes(t.getTicketTypes());
        x.setSchedules(t.getSchedules());
        x.setTimelines(t.getTimelines());
        x.setCreatedAt(t.getCreatedAt());
        return x;
    }

    private static String json(JsonNode node) {
        return node == null ? null : node.toString();
    }

    /**
     * The {@code text[]} literal the native insert needs. A second copy of this lives in
     * {@code EventRepositoryCustomImpl} for the event slice's own insert and update - kept separate
     * rather than shared, so neither slice has to reach into the other for six lines.
     */
    private static String pgArray(List<String> values) {
        if (values == null || values.isEmpty()) return "{}";
        return "{" + values.stream().map(value -> "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"").collect(java.util.stream.Collectors.joining(",")) + "}";
    }

    private static ResponseStatusException badRequest(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
