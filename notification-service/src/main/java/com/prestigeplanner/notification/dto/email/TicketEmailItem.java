package com.prestigeplanner.notification.dto.email;

public record TicketEmailItem(
        String ticketCode,
        TicketTypeSnapshot ticketType,
        String dynamicQrUrl) {

    public TicketEmailItem(String ticketCode, TicketTypeSnapshot ticketType) {
        this(ticketCode, ticketType, null);
    }
}
