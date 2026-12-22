package com.prestigeplanner.ticket.dto.request;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TicketLineRequest {
    private UUID ticketTypeId;

    private Integer quantity;

    private List<String> seatKeys;

    private Map<String, String> seatLabels;

    public TicketLineRequest(UUID ticketTypeId, Integer quantity) {
        this(ticketTypeId, quantity, null, null);
    }
}
