package com.prestigeplanner.marketplace.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;
import java.time.Instant;

@Entity
@Table(name = "service_bookings")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ServiceBooking {

    @Id
    @Column(nullable = false, unique = true, length = 64)
    private String id;

    @Column(name = "service_id", nullable = false, length = 64)
    private String serviceId;

    @Column(name = "service_name", nullable = false, length = 255)
    private String serviceName;

    @Column(name = "vendor_id", length = 64)
    private String vendorId;

    @Column(name = "vendor_name", length = 255)
    private String vendorName;

    @Column(name = "vendor_phone", length = 32)
    private String vendorPhone;

    @Column(name = "vendor_email", length = 128)
    private String vendorEmail;

    @Column(name = "organizer_id", length = 64)
    private String organizerId;

    @Column(name = "organizer_name", length = 255)
    private String organizerName;

    @Column(name = "organizer_phone", length = 32)
    private String organizerPhone;

    @Column(name = "organizer_email", length = 128)
    private String organizerEmail;

    @Column(name = "event_id", length = 64)
    private String eventId;

    @Column(name = "event_name", length = 255)
    private String eventName;

    @Column(name = "event_date", length = 64)
    private String eventDate;

    @Column(name = "event_location", length = 512)
    private String eventLocation;

    @Column(name = "event_start_at")
    private Instant eventStartAt;

    @Column(name = "event_end_at")
    private Instant eventEndAt;

    @Column(name = "quoted_price")
    private Long quotedPrice;

    @Column(name = "deposit_amount")
    private Long depositAmount;

    @Column(name = "deposit_payment_id", length = 36)
    private String depositPaymentId;

    @com.fasterxml.jackson.annotation.JsonIgnore
    @Column(name = "late_deposit") private Boolean lateDeposit;
    @com.fasterxml.jackson.annotation.JsonIgnore
    @Column(name = "deposit_link_cancelled") private Boolean depositLinkCancelled;
    @com.fasterxml.jackson.annotation.JsonIgnore
    @Column(name = "shortfall_link_cancelled") private Boolean shortfallLinkCancelled;

    @Column(name = "deposit_paid_at")
    private Instant depositPaidAt;

    @Column(name = "shortfall_payment_id", length = 36)
    private String shortfallPaymentId;

    @Column(name = "shortfall_amount")
    private Long shortfallAmount;

    @Column(name = "shortfall_paid_at")
    private Instant shortfallPaidAt;

    @Column(name = "deposit_verified_at")
    private LocalDateTime depositVerifiedAt;

    @Column(name = "cancelled_at")
    private Instant cancelledAt;

    @Column(name = "cancelled_by", length = 16)
    private String cancelledBy;

    @Column(name = "completed_at") private Instant completedAt;
    @Column(name = "acceptance_deadline") private Instant acceptanceDeadline;
    @Column(name = "work_accepted_at") private Instant workAcceptedAt;
    @Builder.Default
    @Column(name = "auto_accepted", columnDefinition = "boolean default false") private Boolean autoAccepted = false;
    @Column(name = "dispute_reason", columnDefinition = "TEXT") private String disputeReason;
    @Column(name = "disputed_at") private Instant disputedAt;
    @Column(name = "cancel_reason", columnDefinition = "TEXT") private String cancelReason;

    @Column(name = "dispute_resolution") private String disputeResolution;
    @Column(name = "dispute_resolution_note", columnDefinition = "TEXT") private String disputeResolutionNote;
    @Column(name = "dispute_resolved_by") private String disputeResolvedBy;
    @Column(name = "dispute_resolved_at") private Instant disputeResolvedAt;
    @Column(name = "settlement_outcome") private String settlementOutcome;
    @Column(name = "amount_from_tickets") private Long amountFromTickets;
    @Column(name = "deposit_refunded_at") private Instant depositRefundedAt;

    @Column(name = "settled_at")
    private Instant settledAt;

    @Column(name = "deposit_verified_by", length = 64)
    private String depositVerifiedBy;

    /**
     * REQUESTED, ACCEPTED, CONFIRMED, IN_PROGRESS, COMPLETED, WORK_ACCEPTED, DISPUTED, REFUNDED, CANCELLED
     */
    @Column(nullable = false, length = 32)
    @Builder.Default
    private String status = "REQUESTED";

    /**
     * PENDING, SUBMITTED, REVISION_NEEDED, CONFIRMED, SKIPPED
     */
    @Column(name = "survey_status", length = 32)
    private String surveyStatus;

    /**
     * DRAFT, PARTIALLY_SIGNED, SIGNED
     */
    @Column(name = "contract_status", length = 32)
    private String contractStatus;

    @Column(columnDefinition = "TEXT")
    private String notes;

    @Column(name = "created_at")
    @Builder.Default
    private LocalDateTime createdAt = LocalDateTime.now();
}
