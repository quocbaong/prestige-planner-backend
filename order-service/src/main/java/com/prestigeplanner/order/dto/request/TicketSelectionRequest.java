package com.prestigeplanner.order.dto.request;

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
public class TicketSelectionRequest {
    private UUID ticketTypeId;

    private int quantity;

    private List<String> seatKeys;

    private Map<String, String> seatLabels;

    public TicketSelectionRequest(UUID ticketTypeId, int quantity) {
        this(ticketTypeId, quantity, null, null);
    }
}
