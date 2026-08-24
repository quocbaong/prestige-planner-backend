package com.prestigeplanner.ticket;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;

/** Coordinates external QR storage before the short local DB transaction. */
@Service
@ConditionalOnProperty(name = "prestigeplanner.ticket.persistence-enabled", havingValue = "true")
final class TicketConfirmationService {
    private final TicketStore store;
    private final StaticQrImageProvider qrImages;

    TicketConfirmationService(TicketStore store, StaticQrImageProvider qrImages) {
        this.store = store;
        this.qrImages = qrImages;
    }

    List<TicketItem> confirm(UUID registrationId) {
        List<PendingQrTicket> pending = store.pendingQrTickets(registrationId);
        if (pending.isEmpty()) {
            return store.tickets(registrationId);
        }

        List<StaticQrArtifact> artifacts = pending.stream().map(ticket -> {
            String content = "ticket://event/" + ticket.eventId() + "/ticket/" + ticket.ticketCode();
            String imageUrl = qrImages.generateAndStore(ticket.ticketId(), content);
            String token = "QR-" + ticket.ticketId().toString().substring(0, 8) + "-" +
                    UUID.randomUUID().toString().substring(0, 8);
            return new StaticQrArtifact(ticket.ticketId(), token, imageUrl);
        }).toList();

        return store.persistConfirmation(registrationId, artifacts);
    }
}
