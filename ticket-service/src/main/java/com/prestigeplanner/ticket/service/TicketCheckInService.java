package com.prestigeplanner.ticket.service;

import com.prestigeplanner.ticket.dto.request.CheckInRequest;
import com.prestigeplanner.ticket.dto.response.CheckInResultResponse;

import java.util.UUID;

public interface TicketCheckInService {
    CheckInResultResponse checkIn(CheckInRequest request, UUID operatorId);
    java.util.Map<String, Long> checkInPolicy();
}
