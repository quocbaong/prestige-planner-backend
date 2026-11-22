package com.prestigeplanner.user.kafka.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.user.kafka.event.KafkaEventEnvelope;
import com.prestigeplanner.user.kafka.event.UserRegisteredEvent;
import com.prestigeplanner.user.kafka.event.UserRoleChangedEvent;
import com.prestigeplanner.user.kafka.event.UserStatusChangedEvent;
import com.prestigeplanner.user.kafka.event.UserVerificationChangedEvent;
import com.prestigeplanner.user.repository.AttendeeProfileRepository;
import com.prestigeplanner.user.repository.VendorProfileRepository;
import com.prestigeplanner.user.repository.UpgradeRequestRepository;
import com.prestigeplanner.user.repository.OrganizerProfileRepository;
import com.prestigeplanner.user.repository.UserInboxRepository;
import com.prestigeplanner.user.entity.UserProfile;
import com.prestigeplanner.user.repository.UserProfileRepository;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Component
public class UserRegisteredConsumer {
    private static final Logger log = LoggerFactory.getLogger(UserRegisteredConsumer.class);
    private final UserInboxRepository inbox;
    private final UserProfileRepository users;
    private final OrganizerProfileRepository organizers;
    private final AttendeeProfileRepository attendees;
    private final VendorProfileRepository vendors;
    private final UpgradeRequestRepository upgrades;
    private final ObjectMapper json;

    public UserRegisteredConsumer(
            UserInboxRepository inbox,
            UserProfileRepository users,
            OrganizerProfileRepository organizers,
            AttendeeProfileRepository attendees,
            VendorProfileRepository vendors,
            UpgradeRequestRepository upgrades,
            ObjectMapper json) {
        this.inbox = inbox;
        this.users = users;
        this.organizers = organizers;
        this.attendees = attendees;
        this.vendors = vendors;
        this.upgrades = upgrades;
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
                && !"UserRoleChanged".equals(type)
                && !"UserStatusChanged".equals(type)) return;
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
            if ("ORGANIZER".equals(event.role())) {
                String name = event.fullName();
                if (name == null || name.isBlank())
                    name = users.find(event.userId()).map(UserProfile::getFullName).orElse(null);
                organizers.create(event.userId(), name);
                upgrades.findFirstByUserIdAndTargetRoleAndStatusInOrderByReviewedAtDesc(event.userId(), "ORGANIZER", java.util.List.of("APPROVED", "APPROVING"))
                        .ifPresent(request -> organizers.copyApproved(event.userId(), request));
            } else if ("VENDOR".equals(event.role())) {
                vendors.create(event.userId());
                upgrades.findFirstByUserIdAndTargetRoleAndStatusInOrderByReviewedAtDesc(event.userId(), "VENDOR", java.util.List.of("APPROVED", "APPROVING"))
                        .ifPresent(request -> vendors.copyApproved(event.userId(), request));
            } else if ("ATTENDEE".equals(event.role())) {
                organizers.clearVerification(event.userId());
                vendors.clearVerification(event.userId());
            }
        } else if ("UserStatusChanged".equals(type)) {
            UserStatusChangedEvent event = json.treeToValue(envelope.payload(), UserStatusChangedEvent.class);
            if ("ACTIVE".equals(event.status()) || "LOCKED".equals(event.status())) {
                users.updateStatus(event.userId(), event.status());
            } else {
                log.warn("Ignoring unknown user status {} for user {}", event.status(), event.userId());
            }
        } else {
            UserVerificationChangedEvent event =
                    json.treeToValue(envelope.payload(), UserVerificationChangedEvent.class);
            users.updateVerified(event.userId(), event.isVerified());
        }
    }
}
