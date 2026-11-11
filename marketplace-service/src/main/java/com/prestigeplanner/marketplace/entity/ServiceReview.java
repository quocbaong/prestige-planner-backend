package com.prestigeplanner.marketplace.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;

@Entity
@Table(name = "service_reviews")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ServiceReview {

    @Id
    @Column(nullable = false, unique = true, length = 64)
    private String id;

    @Column(name = "booking_id", nullable = false, length = 64)
    private String bookingId;

    @Column(name = "service_id", nullable = false, length = 64)
    private String serviceId;

    @Column(name = "service_name", length = 255)
    private String serviceName;

    @Column(name = "vendor_id", length = 64)
    private String vendorId;

    @Column(name = "vendor_name", length = 255)
    private String vendorName;

    @Column(name = "organizer_id", length = 64)
    private String organizerId;

    @Column(name = "organizer_name", length = 255)
    private String organizerName;

    @Column(nullable = false)
    private Integer rating;

    @Column(columnDefinition = "TEXT")
    private String tags;

    @Column(columnDefinition = "TEXT")
    private String comment;

    @Column(name = "created_at")
    @Builder.Default
    private LocalDateTime createdAt = LocalDateTime.now();
}

