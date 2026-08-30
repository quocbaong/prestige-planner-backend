package com.prestigeplanner.ticket.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TicketMetricResponse {
    private UUID eventId;
    private long soldTickets;
    private long activeTickets;
    private long checkedInTickets;
    private long cancelledTickets;
    private double checkinRate;
    private long totalCapacity;
    private long availableTickets;
    private long qrIssuedTickets;
    private long ticketTypeCount;

    public TicketMetricResponse(
            UUID eventId,
            long soldTickets,
            long activeTickets,
            long checkedInTickets,
            long cancelledTickets,
            double checkinRate) {
        this(
                eventId,
                soldTickets,
                activeTickets,
                checkedInTickets,
                cancelledTickets,
                checkinRate,
                0,
                0,
                0,
                0);
    }
}
