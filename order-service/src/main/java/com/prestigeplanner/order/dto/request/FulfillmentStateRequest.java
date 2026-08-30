package com.prestigeplanner.order.dto.request;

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
public class FulfillmentStateRequest {
    private UUID registrationId;

    private UUID eventId;

    private List<TicketSelectionRequest> tickets;
}
