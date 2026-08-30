package com.prestigeplanner.ticket.service.impl;

import com.prestigeplanner.ticket.dto.request.CheckInRequest;
import com.prestigeplanner.ticket.dto.response.TicketItemResponse;
import com.prestigeplanner.ticket.service.*;

import lombok.RequiredArgsConstructor;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
@ConditionalOnProperty(name = "prestigeplanner.ticket.persistence-enabled", havingValue = "true")
@RequiredArgsConstructor
public class TicketCheckInServiceImpl implements TicketCheckInService {
    private final TicketApplicationService application;

    @Override
    public TicketItemResponse checkIn(CheckInRequest request, UUID operatorId) {
        return application.checkin(request, operatorId);
    }
}
