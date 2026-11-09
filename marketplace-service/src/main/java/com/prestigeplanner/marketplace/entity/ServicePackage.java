package com.prestigeplanner.marketplace.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

@Entity
@Table(name = "service_packages")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ServicePackage {

    @Id
    @Column(nullable = false, unique = true, length = 64)
    private String id;

    @Column(nullable = false, length = 255)
    private String name;

    @Column(name = "category_id", nullable = false, length = 64)
    private String categoryId;

    @Column(name = "category_name", nullable = false, length = 128)
    private String categoryName;

    @Column(name = "vendor_id", length = 64)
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

    @Column(name = "vendor_verified")
    @Builder.Default
    private Boolean vendorVerified = true;

    @Transient
    @Builder.Default
    private Double vendorResponseRate = 100.0;

    @Transient
    private Integer vendorAvgResponseMinutes;

    @Transient
    private Double rankScore;

    @Column(nullable = false)
    private Long price;

    @Column(name = "price_unit", length = 64)
    private String priceUnit;

    @Column(name = "deposit_rate")
    @Builder.Default
    private Integer depositRate = 30;

    /**
     * PENDING, ACTIVE, PAUSED, REVISION, REJECTED
     */
    @Column(nullable = false, length = 32)
    @Builder.Default
    private String status = "PENDING";

    @Column(name = "lead_time", length = 128)
    private String leadTime;

    @Column(length = 128)
    private String capacity;

    @Builder.Default
    private Double rating = 5.0;

    @Column(name = "review_count")
    @Builder.Default
    private Integer reviewCount = 0;

    @Column(name = "bookings_count")
    @Builder.Default
    private Integer bookingsCount = 0;

    @Column(length = 64)
    @Builder.Default
    private String revenue = "0M";

    @Column(name = "image_url", columnDefinition = "TEXT")
    private String imageUrl;

    @Column(columnDefinition = "TEXT")
    private String description;

    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "service_included_items", joinColumns = @JoinColumn(name = "service_id"))
    @Column(name = "item", length = 512)
    @Builder.Default
    private List<String> includedItems = new ArrayList<>();

    @Column(name = "cancellation_policy", columnDefinition = "TEXT")
    private String cancellationPolicy;

    @Column(name = "admin_note", columnDefinition = "TEXT")
    private String adminNote;

    @Column(name = "revision_reason", columnDefinition = "TEXT")
    private String revisionReason;

    @Column(name = "rejection_reason", columnDefinition = "TEXT")
    private String rejectionReason;

    @Column(name = "created_at")
    @Builder.Default
    private LocalDateTime createdAt = LocalDateTime.now();

    @Column(name = "approved_at")
    private LocalDateTime approvedAt;
}
