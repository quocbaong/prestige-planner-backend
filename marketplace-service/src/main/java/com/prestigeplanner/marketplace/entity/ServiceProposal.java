package com.prestigeplanner.marketplace.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;

@Entity
@Table(name = "service_proposals")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ServiceProposal {

    @Id
    @Column(nullable = false, unique = true, length = 64)
    private String id;

    @Column(name = "request_id", nullable = false, length = 64)
    private String requestId;

    @Column(name = "vendor_id", nullable = false, length = 64)
    private String vendorId;

    @Column(name = "vendor_name", length = 255)
    private String vendorName;

    @Column(name = "vendor_phone", length = 32)
    private String vendorPhone;

    @Column(name = "vendor_email", length = 128)
    private String vendorEmail;

    @Column(name = "vendor_avatar", length = 512)
    private String vendorAvatar;

    @Column(name = "vendor_rating")
    @Builder.Default
    private Double vendorRating = 5.0;

    @Column(name = "proposed_price", nullable = false)
    private Long proposedPrice;

    @Column(name = "deposit_amount")
    private Long depositAmount;

    @Column(name = "scope_of_work", columnDefinition = "TEXT")
    private String scopeOfWork;

    @Column(name = "service_id", length = 64)
    private String serviceId;

    @Column(columnDefinition = "TEXT")
    private String notes;

    /**
     * PENDING, ACCEPTED, REJECTED
     */
    @Column(nullable = false, length = 32)
    @Builder.Default
    private String status = "PENDING";

    @Column(name = "created_at")
    @Builder.Default
    private LocalDateTime createdAt = LocalDateTime.now();
}

