package com.prestigeplanner.order.kafka.event;

import com.prestigeplanner.order.dto.response.OrderTicketItemResponse;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public record RegistrationConfirmedEvent(
        UUID registrationId,
        Attendee attendee,
        Organizer organizer,
        EventSnapshot event,
        BigDecimal finalAmount,
        List<Ticket> tickets) {

    public Map<String, Object> toPayload() {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("registrationId", registrationId);
        payload.put("attendee", attendee);
        payload.put("organizer", organizer);
        payload.put("event", event);
        payload.put("finalAmount", finalAmount);
        payload.put("tickets", tickets);
        return payload;
    }

    public static Ticket ticket(OrderTicketItemResponse value) {
        return new Ticket(
                value.getId(),
                value.getTicketCode(),
                value.getTicketTypeName(),
                value.getTicketPrice(),
                value.getStatus(),
                value.getQrCodeToken(),
                value.getQrImageUrl(),
                value.getCheckedInAt());
    }

    public record Attendee(UUID id, String email, String displayName) {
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

    public record Ticket(
            UUID id,
            String ticketCode,
            String ticketTypeName,
            BigDecimal ticketPrice,
            String status,
            String qrCodeToken,
            String qrImageUrl,
            Instant checkedInAt) {
    }
}
