package com.prestigeplanner.user.kafka.consumer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.user.repository.AttendeeProfileRepository;
import com.prestigeplanner.user.repository.OrganizerProfileRepository;
import com.prestigeplanner.user.repository.UserInboxRepository;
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
        JsonNode envelope = json.readTree(payload);
        UUID eventId = UUID.fromString(envelope.get("eventId").asText());
        String type = envelope.get("eventType").asText();
        if (!"UserRegistered".equals(type) && !"UserVerificationChanged".equals(type)) return;
        JsonNode e = envelope.get("payload");
        String correlationId = envelope.path("correlationId").asText(eventId.toString());
        if (!inbox.begin(eventId, type, correlationId)) return;
        UUID userId = UUID.fromString(e.get("userId").asText());
        if ("UserRegistered".equals(type)) {
            String role = e.get("role").asText();
            users.create(
                    userId, e.get("email").asText(), role, e.path("isVerified").asBoolean(false));
            if ("ORGANIZER".equals(role))
                organizers.create(
                        userId,
                        e.path("companyName").asText().isBlank()
                                ? e.path("fullName").asText()
                                : e.path("companyName").asText());
            else attendees.create(userId, e.path("fullName").asText());
        } else if ("UserVerificationChanged".equals(type))
            users.updateVerified(userId, e.get("isVerified").asBoolean());
    }
}
