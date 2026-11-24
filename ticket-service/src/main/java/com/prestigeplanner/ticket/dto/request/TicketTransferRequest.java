package com.prestigeplanner.ticket.dto.request;

public record TicketTransferRequest(
        String recipientEmail,
        String recipientName,
        String senderName,
        String eventTitle,
        String venue,
        String address,
        String startDate,
        String seatNumber
) {}
