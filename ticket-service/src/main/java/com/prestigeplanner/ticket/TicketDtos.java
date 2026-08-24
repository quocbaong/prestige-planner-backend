package com.prestigeplanner.ticket;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

record TicketTypeRequest(String name, String description, BigDecimal price, Integer totalQuantity, Integer maxPerOrder, Instant saleStartDate, Instant saleEndDate) {}
record TicketTypeUpdate(String name, String description, BigDecimal price, Integer totalQuantity, Integer maxPerOrder, Instant saleStartDate, Instant saleEndDate, Boolean isActive) {}
record TicketTypeResponse(UUID id, UUID eventId, String name, String description, BigDecimal price, Integer totalQuantity, Integer soldQuantity, Integer maxPerOrder, Instant saleStartDate, Instant saleEndDate, Boolean isActive, Instant createdAt, Instant updatedAt) {}
record TicketLine(UUID ticketTypeId, Integer quantity) {}
record TicketQuoteRequest(UUID eventId, List<TicketLine> tickets) {}
record TicketQuoteLine(UUID ticketTypeId, String name, BigDecimal price, Integer maxPerOrder, Integer availableQuantity, Boolean active) {}
record TicketQuoteResponse(UUID eventId, List<TicketQuoteLine> tickets, BigDecimal totalAmount) {}
record IssueTicketRequest(UUID registrationId, UUID eventId, UUID attendeeId, String holderName, String holderEmail, String holderPhone, List<TicketLine> tickets, Boolean confirmed) {}
record RepairIssueRequest(UUID registrationId, UUID eventId, List<TicketLine> tickets,
                          String holderName, String holderEmail, String holderPhone) {}
record FulfillmentStateRequest(UUID registrationId, UUID eventId, List<TicketLine> tickets) {}
record FulfillmentStateResponse(boolean itemsMatch, boolean qrComplete, List<TicketItem> tickets) {}
record TicketItem(UUID id, String ticketCode, String ticketTypeName, BigDecimal ticketPrice, String status, String qrCodeToken, String qrImageUrl, Instant checkedInAt) {}
@com.fasterxml.jackson.annotation.JsonIgnoreProperties(ignoreUnknown = true)
record CheckinRequest(UUID eventId, String token, String ticketCode) {}
record EventOwnership(UUID eventId, UUID organizerId) {}
record TicketMetricResponse(UUID eventId, long soldTickets, long activeTickets, long checkedInTickets, long cancelledTickets, double checkinRate, long totalCapacity, long availableTickets, long qrIssuedTickets, long ticketTypeCount) {
    TicketMetricResponse(UUID eventId, long soldTickets, long activeTickets, long checkedInTickets, long cancelledTickets, double checkinRate) { this(eventId,soldTickets,activeTickets,checkedInTickets,cancelledTickets,checkinRate,0,0,0,0); }
}
record TicketReportResponse(UUID eventId, String owner, TicketMetricResponse metrics, List<TicketTypeResponse> ticketTypes, List<TicketItem> tickets) {}
record PendingQrTicket(UUID ticketId, UUID eventId, String ticketCode) {}
record StaticQrArtifact(UUID ticketId, String token, String imageUrl) {}
