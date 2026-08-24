package com.prestigeplanner.order;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

record RegisterEventRequest(List<TicketSelection> tickets, String couponCode, String notes) {}
record TicketSelection(UUID ticketTypeId, int quantity) {}
record OrderTicketItem(UUID id, String ticketCode, String ticketTypeName, BigDecimal ticketPrice, String status, String qrCodeToken, String qrImageUrl, Instant checkedInAt) {}
record RegistrationResponse(UUID id, UUID eventId, String eventTitle, UUID attendeeId, String attendeeName, String attendeeEmail, String status, BigDecimal totalAmount, BigDecimal finalAmount, Instant createdAt) {}
record RegistrationDetailResponse(UUID id, UUID eventId, String eventTitle, Instant eventStartDate, Instant eventEndDate, String eventVenue, String eventCategory, String eventBannerUrl, UUID attendeeId, String attendeeName, String attendeeEmail, String status, BigDecimal totalAmount, BigDecimal discountAmount, BigDecimal finalAmount, String couponCode, String notes, Instant confirmedAt, Instant cancelledAt, Instant createdAt, List<OrderTicketItem> tickets, String paymentUrl) {}
record EventSnapshot(UUID eventId, UUID organizerId, String title, String status, Boolean isSalesActive, Instant startDate, Instant endDate, String venue, String category, String bannerUrl) {}
record TicketQuoteRequest(UUID eventId, List<TicketSelection> tickets) {}
record TicketQuoteLine(UUID ticketTypeId, String name, BigDecimal price, Integer maxPerOrder, Integer availableQuantity, Boolean active) {}
record TicketQuoteResponse(UUID eventId, List<TicketQuoteLine> tickets, BigDecimal totalAmount) {}
record IssueTicketRequest(UUID registrationId, UUID eventId, UUID attendeeId, String holderName, String holderEmail, String holderPhone, List<TicketSelection> tickets, Boolean confirmed) {}
record RepairIssueRequest(UUID registrationId, UUID eventId, List<TicketSelection> tickets,
                          String holderName, String holderEmail, String holderPhone) {}
record FulfillmentStateRequest(UUID registrationId, UUID eventId, List<TicketSelection> tickets) {}
record FulfillmentStateResponse(boolean itemsMatch, boolean qrComplete, List<OrderTicketItem> tickets) {}
record PaymentAuthorization(String paymentId, String status, String paymentUrl, String message) {}
record OrderMetricsResponse(UUID eventId, String owner, long registrationCount, long attendeeCount, long confirmedCount, long pendingCount, long cancelledCount, long refundedCount, long ticketQuantity, BigDecimal completedAmount, BigDecimal averageOrderValue, double completionRate) {}
record OrderRegistrationReportRow(UUID registrationId, UUID attendeeId, String attendeeName, String attendeeEmail, String status, BigDecimal totalAmount, BigDecimal finalAmount, Instant createdAt) {}
record OrderItemReportRow(UUID ticketTypeId, long quantity, BigDecimal unitPrice, BigDecimal amount) {}
record OrderReportResponse(UUID eventId, String owner, OrderMetricsResponse metrics, List<OrderRegistrationReportRow> registrations, List<OrderItemReportRow> itemBreakdown) {}
