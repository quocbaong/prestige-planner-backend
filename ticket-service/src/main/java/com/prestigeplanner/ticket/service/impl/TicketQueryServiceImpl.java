package com.prestigeplanner.ticket.service.impl;

import com.prestigeplanner.ticket.dto.request.FulfillmentStateRequest;
import com.prestigeplanner.ticket.dto.request.TicketQuoteRequest;
import com.prestigeplanner.ticket.dto.response.FulfillmentStateResponse;
import com.prestigeplanner.ticket.dto.response.TicketItemResponse;
import com.prestigeplanner.ticket.dto.response.TicketQuoteResponse;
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
public class TicketQueryServiceImpl implements TicketQueryService {
    private final TicketApplicationService application;

    @Override
    public TicketQuoteResponse quote(TicketQuoteRequest request) {
        return application.quote(request);
    }

    @Override
    public FulfillmentStateResponse fulfillment(FulfillmentStateRequest request) {
        return application.fulfillment(request);
    }

    @Override
    public List<TicketItemResponse> tickets(UUID registrationId) {
        return application.tickets(registrationId);
    }

    @Override
    public List<TicketTypeResponse> ensureDefault(UUID eventId) {
        return application.ensureDefault(eventId);
    }

    @Override
    public List<TicketTypeResponse> eventTicketTypes(UUID eventId) {
        return application.list(eventId);
    }
}
