package com.prestigeplanner.ticket.service;

import com.prestigeplanner.ticket.dto.request.CreateTicketTypeRequest;
import com.prestigeplanner.ticket.dto.request.UpdateTicketTypeRequest;
import com.prestigeplanner.ticket.dto.response.TicketTypeResponse;

import java.util.List;
import java.util.UUID;

public interface TicketTypeService {
    List<TicketTypeResponse> list(UUID eventId, UUID organizerId);

    TicketTypeResponse create(UUID eventId, UUID organizerId, CreateTicketTypeRequest request);

    TicketTypeResponse update(
            UUID eventId, UUID organizerId, UUID id, UpdateTicketTypeRequest request);

    void delete(UUID eventId, UUID organizerId, UUID id);
}
