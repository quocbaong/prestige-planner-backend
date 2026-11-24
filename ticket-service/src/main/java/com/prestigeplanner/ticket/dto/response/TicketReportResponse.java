package com.prestigeplanner.ticket.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;
import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TicketReportResponse {
    private UUID eventId;

    private String owner;

    private TicketMetricResponse metrics;

    private List<TicketTypeResponse> ticketTypes;

    private List<TicketReportRowResponse> tickets;
}
