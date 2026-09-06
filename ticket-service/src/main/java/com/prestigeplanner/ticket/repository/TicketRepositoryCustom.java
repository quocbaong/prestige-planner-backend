package com.prestigeplanner.ticket.repository;

import com.prestigeplanner.ticket.dto.request.*;
import com.prestigeplanner.ticket.dto.response.*;

import org.springframework.transaction.annotation.Transactional;

import java.util.*;

public interface TicketRepositoryCustom {
    List<Map<String, Object>> types(UUID e);

    Map<String, Object> type(UUID id);

    UUID insertType(UUID e, CreateTicketTypeRequest r);

    void updateType(UUID id, UpdateTicketTypeRequest r);

    void deleteType(UUID id);

    TicketTypeResponse response(Map<String, Object> m);

    TicketQuoteResponse quote(TicketQuoteRequest r);

    List<TicketItemResponse> issue(IssueTicketRequest r);

    List<TicketItemResponse> repairIssue(RepairIssueRequest r);

    List<PendingQrTicketResponse> pendingQrTickets(UUID id);

    @Transactional
    List<TicketItemResponse> persistConfirmation(UUID id, List<StaticQrArtifactResponse> artifacts);

    @Transactional
    List<TicketItemResponse> prepareConfirmation(UUID id, List<StaticQrArtifactResponse> artifacts, Integer maxAttendees);

    @Transactional
    List<TicketItemResponse> activate(UUID id);

    @Transactional
    List<TicketItemResponse> release(UUID id);

    List<TicketItemResponse> tickets(UUID id);

    FulfillmentStateResponse fulfillment(FulfillmentStateRequest r);

    TicketItemResponse checkin(CheckInRequest r, UUID by);

    TicketMetricResponse metrics(UUID e);

    List<TicketItemResponse> ticketsByEvent(UUID e);
}
