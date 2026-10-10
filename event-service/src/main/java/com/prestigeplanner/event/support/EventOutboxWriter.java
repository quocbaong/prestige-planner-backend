package com.prestigeplanner.event.support;

import com.fasterxml.jackson.databind.ObjectMapper;

import com.prestigeplanner.event.config.CorrelationContext;
import com.prestigeplanner.event.repository.EventRepository;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.UUID;

/**
 * The one place a domain event becomes a row in the outbox - the write side, the counterpart to
 * {@link com.prestigeplanner.event.kafka.producer.EventOutboxPublisher}, which claims those rows
 * and puts them on Kafka. Writer and publisher are named apart on purpose: this one appends, that
 * one drains.
 *
 * <p>This exists because the mapper's twin problem had grown back in the emitting services:
 * {@code EventManagementServiceImpl}, {@code AdminEventServiceImpl} and
 * {@code InvitationServiceImpl} each carried their own copy of the same six lines - the same topic
 * literal, the same correlation lookup, the same {@code convertValue} into a map. That is not a
 * style question. The three copies could not be kept in step by anything but hand, and the failures
 * are silent ones: a topic changed in one copy sends that event to a topic nobody consumes, and the
 * repository side that wraps the payload reads {@code organizerId} back out of it to fill the
 * envelope's user slot, so an event record that stops carrying that field degrades to a null slot
 * rather than an error.
 *
 * <p>The type string is passed through untouched, and that matters more than it looks. The drain
 * loop string-compares it - {@code "invitation.created"} is what makes it fan an invitation out to
 * the notification-commands topic as well - so the casing is load-bearing, and the event lifecycle
 * emitting {@code "EventPublished"} beside it is not an inconsistency to tidy up.
 *
 * <p>The row is written in the caller's transaction, not a new one, so it commits and rolls back
 * with the domain change that produced it. That atomicity is what the outbox pattern rests on, and
 * it is pinned by {@code domainAndOutboxRollbackTogether}.
 */
@Component
@RequiredArgsConstructor
public class EventOutboxWriter {

    private static final String EVENT_TOPIC = "prestige-planner.event.events.v1";

    private final EventRepository events;
    private final ObjectMapper json;

    /**
     * Appends one row for {@code event}, keyed by {@code aggregateId} under the event topic. The
     * envelope is built on the way out, so an un-serialisable event fails at the write rather than
     * at delivery.
     */
    public void write(String type, UUID aggregateId, Object event) {
        events.outbox(
                UUID.randomUUID(),
                aggregateId,
                type,
                json.convertValue(event, Map.class),
                CorrelationContext.current(),
                EVENT_TOPIC);
    }
}
