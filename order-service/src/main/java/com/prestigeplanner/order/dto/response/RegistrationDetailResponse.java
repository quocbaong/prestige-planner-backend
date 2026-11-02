package com.prestigeplanner.order.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RegistrationDetailResponse {
    private UUID id;
    private String orderNumber;


    private UUID eventId;

    private String eventTitle;

    private Instant eventStartDate;

    private Instant eventEndDate;

    private String eventVenue;

    private String eventCategory;

    private String eventBannerUrl;

    private UUID attendeeId;

    private String attendeeName;

    private String attendeeEmail;

    private String status;

    private BigDecimal totalAmount;

    private BigDecimal discountAmount;

    private BigDecimal finalAmount;

    private String couponCode;

    private String notes;

    private Instant confirmedAt;

    private Instant cancelledAt;

    private Instant createdAt;

    private List<OrderTicketItemResponse> tickets;

    private String paymentUrl;

    /** The reading half of the public event URL - /events/{eventId}/{eventSlug}. */
    private String eventSlug;

    /**
     * Keeps source compatibility for callers that construct the response before eventSlug was added.
     */
    public RegistrationDetailResponse(
            UUID id,
            UUID eventId,
            String eventTitle,
            Instant eventStartDate,
            Instant eventEndDate,
            String eventVenue,
            String eventCategory,
            String eventBannerUrl,
            UUID attendeeId,
            String attendeeName,
            String attendeeEmail,
            String status,
            BigDecimal totalAmount,
            BigDecimal discountAmount,
            BigDecimal finalAmount,
            String couponCode,
            String notes,
            Instant confirmedAt,
            Instant cancelledAt,
            Instant createdAt,
            List<OrderTicketItemResponse> tickets,
            String paymentUrl) {
        this(
                id,
                null,
                eventId,
                eventTitle,
                eventStartDate,
                eventEndDate,
                eventVenue,
                eventCategory,
                eventBannerUrl,
                attendeeId,
                attendeeName,
                attendeeEmail,
                status,
                totalAmount,
                discountAmount,
                finalAmount,
                couponCode,
                notes,
                confirmedAt,
                cancelledAt,
                createdAt,
                tickets,
                paymentUrl,
                null);
    }

    public RegistrationDetailResponse(
            UUID id,
            UUID eventId,
            String eventTitle,
            Instant eventStartDate,
            Instant eventEndDate,
            String eventVenue,
            String eventCategory,
            String eventBannerUrl,
            UUID attendeeId,
            String attendeeName,
            String attendeeEmail,
            String status,
            BigDecimal totalAmount,
            BigDecimal discountAmount,
            BigDecimal finalAmount,
            String couponCode,
            String notes,
            Instant confirmedAt,
            Instant cancelledAt,
            Instant createdAt,
            List<OrderTicketItemResponse> tickets,
            String paymentUrl,
            String eventSlug) {
        this(
                id,
                null,
                eventId,
                eventTitle,
                eventStartDate,
                eventEndDate,
                eventVenue,
                eventCategory,
                eventBannerUrl,
                attendeeId,
                attendeeName,
                attendeeEmail,
                status,
                totalAmount,
                discountAmount,
                finalAmount,
                couponCode,
                notes,
                confirmedAt,
                cancelledAt,
                createdAt,
                tickets,
                paymentUrl,
                eventSlug);
    }
}
