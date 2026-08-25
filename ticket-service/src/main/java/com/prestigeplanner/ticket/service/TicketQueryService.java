package com.prestigeplanner.ticket.service;

import com.prestigeplanner.ticket.dto.request.FulfillmentStateRequest;
import com.prestigeplanner.ticket.dto.request.TicketQuoteRequest;
import com.prestigeplanner.ticket.dto.response.FulfillmentStateResponse;
import com.prestigeplanner.ticket.dto.response.TicketItemResponse;
import com.prestigeplanner.ticket.dto.response.TicketQuoteResponse;
import com.prestigeplanner.ticket.dto.response.TicketTypeResponse;

import java.util.List;
import java.util.UUID;

public interface TicketQueryService {
    TicketQuoteResponse quote(TicketQuoteRequest request);

    FulfillmentStateResponse fulfillment(FulfillmentStateRequest request);

    List<TicketItemResponse> tickets(UUID registrationId);

    List<TicketTypeResponse> ensureDefault(UUID eventId);

    List<TicketTypeResponse> eventTicketTypes(UUID eventId);
}
