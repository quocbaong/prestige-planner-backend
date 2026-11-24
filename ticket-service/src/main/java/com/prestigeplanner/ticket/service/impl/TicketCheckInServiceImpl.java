package com.prestigeplanner.ticket.service.impl;

import com.prestigeplanner.ticket.client.CheckInPushClient;
import com.prestigeplanner.ticket.dto.request.CheckInRequest;
import com.prestigeplanner.ticket.dto.response.CheckInResultResponse;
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
    private CheckInPushClient push;

    @org.springframework.beans.factory.annotation.Autowired
    public void setPush(CheckInPushClient push) { this.push = push; }

    @Override
    public java.util.Map<String, Long> checkInPolicy() { return application.checkInPolicy(); }

    @Override
    public CheckInResultResponse checkIn(CheckInRequest request, UUID operatorId) {
        CheckInResultResponse result = application.checkin(request, operatorId);
        if (push != null) {
            try { push.afterCheckIn(result, operatorId); }
            catch (RuntimeException e) { org.slf4j.LoggerFactory.getLogger(getClass()).warn("Check-in push failed ticketId={} eventId={}", result.ticketId(), result.eventId()); }
        }
        return result;
    }
}
