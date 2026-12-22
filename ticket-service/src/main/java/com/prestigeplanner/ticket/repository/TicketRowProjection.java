package com.prestigeplanner.ticket.repository;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public interface TicketRowProjection {
    UUID getId();
    UUID getEventId();
    String getTicketCode();
    String getTicketTypeName();
    BigDecimal getTicketPrice();
    String getStatus();
    String getQrToken();
    String getQrImageUrl();
    Instant getCheckedInAt();
    String getHolderName();
    String getHolderEmail();
    String getSeatKey();
    String getSeatLabel();
}
