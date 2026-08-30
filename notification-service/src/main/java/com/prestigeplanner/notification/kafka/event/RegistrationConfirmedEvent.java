package com.prestigeplanner.notification.kafka.event;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

public record RegistrationConfirmedEvent(
        UUID registrationId,
        Attendee attendee,
        Organizer organizer,
        EventSnapshot event,
        BigDecimal finalAmount,
        List<Ticket> tickets) {

    public record Attendee(UUID id, String email, String displayName) {
    }

    public record Organizer(UUID id) {
    }

    public record EventSnapshot(
            UUID id,
            String title,
            String startDate,
            String venue,
            String address) {
    }

    public record Ticket(
            UUID id,
            String ticketCode,
            String ticketTypeName,
            BigDecimal ticketPrice,
            String status,
            String qrCodeToken,
            String qrImageUrl,
            String checkedInAt) {
    }
}
