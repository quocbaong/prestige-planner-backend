package com.eventhub.infrastructure.listener;

import com.eventhub.domain.entity.Event;
import com.eventhub.domain.entity.Registration;
import com.eventhub.domain.entity.Ticket;
import com.eventhub.domain.entity.User;
import com.eventhub.domain.event.RegistrationConfirmedEvent;
import com.eventhub.infrastructure.notification.NotificationServiceClient;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;

@Slf4j
@Component
@ConditionalOnProperty(name = "notification.events-enabled", havingValue = "true")
@RequiredArgsConstructor
public class NotificationEventListener {
    private final NotificationServiceClient notifications;

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void handleRegistrationConfirmed(RegistrationConfirmedEvent event) {
        try {
            Registration registration = event.registration();
            Event domainEvent = registration.getEvent();
            User attendee = event.attendee();
            User organizer = domainEvent == null ? null : domainEvent.getOrganizer();
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("registrationId", registration.getId());
            payload.put("attendeeId", attendee.getId());
            payload.put("attendeeEmail", attendee.getEmail());
            payload.put("attendeeName", attendee.getAttendeeProfile() != null ? attendee.getAttendeeProfile().getDisplayName() : attendee.getEmail());
            if (organizer != null) { payload.put("organizerId", organizer.getId()); payload.put("organizerEmail", organizer.getEmail()); }
            if (domainEvent != null) {
                payload.put("eventId", domainEvent.getId()); payload.put("eventTitle", domainEvent.getTitle());
                payload.put("startDate", domainEvent.getStartDate()); payload.put("venue", domainEvent.getVenue()); payload.put("address", domainEvent.getAddress());
            }
            payload.put("finalAmount", registration.getFinalAmount());
            List<Map<String, Object>> tickets = new ArrayList<>();
            if (event.tickets() != null) for (Ticket ticket : event.tickets()) {
                Map<String, Object> row = new LinkedHashMap<>(); row.put("ticketCode", ticket.getTicketCode());
                if (ticket.getTicketType() != null) { row.put("ticketType", ticket.getTicketType().getName()); row.put("price", ticket.getTicketType().getPrice()); }
                tickets.add(row);
            }
            payload.put("tickets", tickets);
            UUID stableEventId = UUID.nameUUIDFromBytes(("registration-confirmed:" + registration.getId()).getBytes(StandardCharsets.UTF_8));
            notifications.event(Map.of("eventId", stableEventId, "eventType", "registration.confirmed", "correlationId", registration.getId().toString(), "occurredAt", Instant.now(), "payload", payload));
        } catch (Exception ex) { log.error("Registration notification relay failed after commit", ex); }
    }
}
