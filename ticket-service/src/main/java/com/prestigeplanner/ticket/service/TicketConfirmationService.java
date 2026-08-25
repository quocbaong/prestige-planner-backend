package com.prestigeplanner.ticket.service;

import com.prestigeplanner.ticket.dto.request.*;
import com.prestigeplanner.ticket.dto.response.*;
import com.prestigeplanner.ticket.qr.StaticQrImageProvider;
import com.prestigeplanner.ticket.repository.TicketRepository;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;

/** Coordinates external QR storage before the short local DB transaction. */
@Service
@ConditionalOnProperty(name = "prestigeplanner.ticket.persistence-enabled", havingValue = "true")
public final class TicketConfirmationService {
    private final TicketRepository store;
    private final StaticQrImageProvider qrImages;

    TicketConfirmationService(TicketRepository store, StaticQrImageProvider qrImages) {
        this.store = store;
        this.qrImages = qrImages;
    }

    List<TicketItemResponse> confirm(UUID registrationId) {
        List<PendingQrTicketResponse> pending = store.pendingQrTickets(registrationId);
        if (pending.isEmpty()) {
            return store.tickets(registrationId);
        }

        List<StaticQrArtifactResponse> artifacts =
                pending.stream()
                        .map(
                                ticket -> {
                                    String content =
                                            "ticket://event/"
                                                    + ticket.getEventId()
                                                    + "/ticket/"
                                                    + ticket.getTicketCode();
                                    String imageUrl =
                                            qrImages.generateAndStore(
                                                    ticket.getTicketId(), content);
                                    String token =
                                            "QR-"
                                                    + ticket.getTicketId()
                                                            .toString()
                                                            .substring(0, 8)
                                                    + "-"
                                                    + UUID.randomUUID().toString().substring(0, 8);
                                    return new StaticQrArtifactResponse(
                                            ticket.getTicketId(), token, imageUrl);
                                })
                        .toList();

        return store.persistConfirmation(registrationId, artifacts);
    }
}
