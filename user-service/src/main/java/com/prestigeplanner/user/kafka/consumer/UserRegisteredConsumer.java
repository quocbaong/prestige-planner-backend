package com.prestigeplanner.user.kafka.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.user.kafka.event.KafkaEventEnvelope;
import com.prestigeplanner.user.kafka.event.UserRegisteredEvent;
import com.prestigeplanner.user.kafka.event.UserRoleChangedEvent;
import com.prestigeplanner.user.kafka.event.UserVerificationChangedEvent;
import com.prestigeplanner.user.repository.AttendeeProfileRepository;
import com.prestigeplanner.user.repository.OrganizerProfileRepository;
import com.prestigeplanner.user.repository.UserInboxRepository;
import com.prestigeplanner.user.entity.UserProfile;
import com.prestigeplanner.user.repository.UserProfileRepository;

import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Component
public class UserRegisteredConsumer {
    private final UserInboxRepository inbox;
    private final UserProfileRepository users;
    private final OrganizerProfileRepository organizers;
    private final AttendeeProfileRepository attendees;
    private final ObjectMapper json;

    public UserRegisteredConsumer(
            UserInboxRepository inbox,
            UserProfileRepository users,
            OrganizerProfileRepository organizers,
            AttendeeProfileRepository attendees,
            ObjectMapper json) {
        this.inbox = inbox;
        this.users = users;
        this.organizers = organizers;
        this.attendees = attendees;
        this.json = json;
    }

    @KafkaListener(topics = "${prestigeplanner.user.events-topic}")
    @Transactional
    public void consume(String payload) throws Exception {
        KafkaEventEnvelope envelope = json.readValue(payload, KafkaEventEnvelope.class);
        UUID eventId = envelope.eventId();
        String type = envelope.eventType();
        if (!"UserRegistered".equals(type)
                && !"UserVerificationChanged".equals(type)
                && !"UserRoleChanged".equals(type)) return;
        String correlationId = envelope.correlationId() == null
                ? eventId.toString()
                : envelope.correlationId();
        if (!inbox.begin(eventId, type, correlationId)) return;
        if ("UserRegistered".equals(type)) {
            UserRegisteredEvent event =
                    json.treeToValue(envelope.payload(), UserRegisteredEvent.class);
            String role = event.role();
            users.create(
                    event.userId(), event.email(), role, event.isVerified());
            if ("ORGANIZER".equals(role))
                organizers.create(
                        event.userId(),
                        event.companyName() == null || event.companyName().isBlank()
                                ? event.fullName()
                                : event.companyName());
            else attendees.create(event.userId(), event.fullName());
        } else if ("UserRoleChanged".equals(type)) {
            UserRoleChangedEvent event =
                    json.treeToValue(envelope.payload(), UserRoleChangedEvent.class);
            users.updateRole(event.userId(), event.role());
            // A promoted organizer needs the profile its events, payouts and bank account hang off;
            // the attendee_profiles row stays, so a VENDOR keeps using it as its personal profile.
            if ("ORGANIZER".equals(event.role())) {
                String name = event.fullName();
                if (name == null || name.isBlank())
                    name = users.find(event.userId()).map(UserProfile::getFullName).orElse(null);
                organizers.create(event.userId(), name);
            }
        } else {
            UserVerificationChangedEvent event =
                    json.treeToValue(envelope.payload(), UserVerificationChangedEvent.class);
            users.updateVerified(event.userId(), event.isVerified());
        }
    }
}
