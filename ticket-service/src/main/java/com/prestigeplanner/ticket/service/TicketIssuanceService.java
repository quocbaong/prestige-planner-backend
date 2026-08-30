package com.prestigeplanner.ticket.service;

import com.prestigeplanner.ticket.dto.request.IssueTicketRequest;
import com.prestigeplanner.ticket.dto.request.RepairIssueRequest;
import com.prestigeplanner.ticket.dto.response.TicketItemResponse;

import java.util.List;
import java.util.UUID;

public interface TicketIssuanceService {
    List<TicketItemResponse> issue(IssueTicketRequest request);

    List<TicketItemResponse> repair(RepairIssueRequest request);

    List<TicketItemResponse> confirm(UUID registrationId);
}
