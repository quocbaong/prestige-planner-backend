package com.prestigeplanner.ticket.service.impl;

import com.prestigeplanner.ticket.dto.request.CreateTicketTypeRequest;
import com.prestigeplanner.ticket.dto.request.UpdateTicketTypeRequest;
import com.prestigeplanner.ticket.dto.response.TicketTypeResponse;
import com.prestigeplanner.ticket.service.*;

import lombok.RequiredArgsConstructor;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;

@Service
@ConditionalOnProperty(name = "prestigeplanner.ticket.persistence-enabled", havingValue = "true")
@RequiredArgsConstructor
public class TicketTypeServiceImpl implements TicketTypeService {
    private final TicketApplicationService application;

    @Override
    public List<TicketTypeResponse> list(UUID eventId, UUID organizerId) {
        return application.list(eventId, organizerId);
    }

    @Override
    public TicketTypeResponse create(
            UUID eventId, UUID organizerId, CreateTicketTypeRequest request) {
        return application.create(eventId, organizerId, request);
    }

    @Override
    public TicketTypeResponse update(
            UUID eventId, UUID organizerId, UUID id, UpdateTicketTypeRequest request) {
        return application.update(eventId, organizerId, id, request);
    }

    @Override
    public void delete(UUID eventId, UUID organizerId, UUID id) {
        application.delete(eventId, organizerId, id);
    }
}
