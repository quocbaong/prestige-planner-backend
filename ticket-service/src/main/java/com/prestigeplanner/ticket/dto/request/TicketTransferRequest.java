package com.prestigeplanner.ticket.dto.request;

public record TicketTransferRequest(
        String recipientEmail,
        String recipientName,
        String senderName,
        String eventTitle,
        String venue,
        String address,
        String startDate,
        String seatNumber,
        Boolean isOnline,
        String eventId
) {
    public TicketTransferRequest(
            String recipientEmail,
            String recipientName,
            String senderName,
            String eventTitle,
            String venue,
            String address,
            String startDate,
            String seatNumber
    ) {
        this(recipientEmail, recipientName, senderName, eventTitle, venue, address, startDate, seatNumber, false, null);
    }
}
