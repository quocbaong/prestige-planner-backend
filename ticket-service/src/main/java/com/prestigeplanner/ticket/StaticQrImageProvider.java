package com.prestigeplanner.ticket;

import java.util.UUID;

/** Generates and stores one immutable, static QR image for a ticket. */
public interface StaticQrImageProvider {
    String generateAndStore(UUID ticketId, String content);
}
