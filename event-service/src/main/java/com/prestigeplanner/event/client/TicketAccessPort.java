package com.prestigeplanner.event.client;

import java.time.Instant;
import java.util.UUID;

public interface TicketAccessPort {
    TicketAccessSnapshot checkAccess(UUID eventId, String email);
    TicketAccessSnapshot onlineCheckIn(UUID eventId, String email);

    record TicketAccessSnapshot(
            boolean hasTicket,
            UUID ticketId,
            String ticketCode,
            String status,
            String holderEmail,
            String holderName,
            Instant checkedInAt
    ) {
        public static TicketAccessSnapshot notFound() {
            return new TicketAccessSnapshot(false, null, null, null, null, null, null);
        }
    }
}
