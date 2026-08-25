package com.prestigeplanner.ticket.service.impl;

import com.prestigeplanner.ticket.dto.request.IssueTicketRequest;
import com.prestigeplanner.ticket.dto.request.RepairIssueRequest;
import com.prestigeplanner.ticket.dto.response.TicketItemResponse;
import com.prestigeplanner.ticket.service.*;

import lombok.RequiredArgsConstructor;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;

@Service
@ConditionalOnProperty(name = "prestigeplanner.ticket.persistence-enabled", havingValue = "true")
@RequiredArgsConstructor
public class TicketIssuanceServiceImpl implements TicketIssuanceService {
    private final TicketApplicationService application;

    @Override
    public List<TicketItemResponse> issue(IssueTicketRequest request) {
        return application.issue(request);
    }

    @Override
    public List<TicketItemResponse> repair(RepairIssueRequest request) {
        return application.repairIssue(request);
    }

    @Override
    public List<TicketItemResponse> confirm(UUID registrationId) {
        return application.confirm(registrationId);
    }
}
