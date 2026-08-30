package com.prestigeplanner.ticket.service;

import com.prestigeplanner.ticket.dto.request.CheckInRequest;
import com.prestigeplanner.ticket.dto.response.TicketItemResponse;

import java.util.UUID;

public interface TicketCheckInService {
    TicketItemResponse checkIn(CheckInRequest request, UUID operatorId);
}
