package com.prestigeplanner.ticket.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class FulfillmentStateResponse {
    private boolean itemsMatch;

    private boolean qrComplete;

    private List<TicketItemResponse> tickets;
}
