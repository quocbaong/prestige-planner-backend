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

    @Column(name = "quoted_price")
    private Long quotedPrice;

    @Column(name = "deposit_amount")
    private Long depositAmount;

    @Column(name = "deposit_verified_at")
    private LocalDateTime depositVerifiedAt;

    @Column(name = "cancelled_at")
    private Instant cancelledAt;

    @Column(name = "deposit_verified_by", length = 64)
    private String depositVerifiedBy;

    /**
     * REQUESTED, ACCEPTED, CONFIRMED, CANCELLED
     */
    @Column(nullable = false, length = 32)
    @Builder.Default
    private String status = "REQUESTED";

    @Column(columnDefinition = "TEXT")
    private String notes;

    @Column(name = "created_at")
    @Builder.Default
    private LocalDateTime createdAt = LocalDateTime.now();
}
