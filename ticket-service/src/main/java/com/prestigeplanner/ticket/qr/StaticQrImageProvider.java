package com.prestigeplanner.ticket.qr;

import com.prestigeplanner.ticket.dto.request.*;
import com.prestigeplanner.ticket.dto.response.*;

import java.util.UUID;

/** Generates and stores one immutable, static QR image for a ticket. */
public interface StaticQrImageProvider {
    String generateAndStore(UUID ticketId, String content);
}
