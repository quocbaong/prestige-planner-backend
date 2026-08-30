package com.prestigeplanner.event.kafka.event;

import java.time.Instant;
import java.util.UUID;

public record InvitationCreatedEvent(
        UUID invitationId,
        String token,
        Invitee invitee,
        Organizer organizer,
        EventSnapshot event,
        String inviteLink) {

    public record Invitee(String email) {
    }

    public record Organizer(UUID id) {
    }

    public record EventSnapshot(
            UUID id,
            String title,
            Instant startDate,
            String venue,
            String address) {
    }
}
