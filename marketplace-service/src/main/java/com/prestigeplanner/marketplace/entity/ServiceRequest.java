package com.prestigeplanner.marketplace.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

@Entity
@Table(name = "service_requests")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ServiceRequest {

    @Id
    @Column(nullable = false, unique = true, length = 64)
    private String id;

    @Column(nullable = false, length = 255)
    private String title;

    @Column(name = "category_id", nullable = false, length = 64)
    private String categoryId;

    @Column(name = "category_name", nullable = false, length = 128)
    private String categoryName;

    @Column(name = "organizer_id", nullable = false, length = 64)
    private String organizerId;

    @Column(name = "organizer_name", length = 255)
    private String organizerName;

    @Column(name = "organizer_phone", length = 32)
    private String organizerPhone;

    @Column(name = "organizer_email", length = 128)
    private String organizerEmail;

    @Column(name = "organizer_avatar", length = 512)
    private String organizerAvatar;

    @Column(name = "event_id", length = 64)
    private String eventId;

    @Column(name = "event_name", length = 255)
    private String eventName;

    @Column(name = "event_date", length = 64)
    private String eventDate;

    @Column(name = "event_location", length = 512)
    private String eventLocation;

    @Column
    private Long budget;

    @Column(name = "expected_attendees")
    private Integer expectedAttendees;

    @Column(columnDefinition = "TEXT")
    private String description;

    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "service_request_required_items", joinColumns = @JoinColumn(name = "request_id"))
    @Column(name = "item", length = 512)
    @Builder.Default
    private List<String> requiredItems = new ArrayList<>();

    @Column(length = 64)
    private String deadline;

    /**
     * OPEN, FULFILLED, CLOSED
     */
    @Column(nullable = false, length = 32)
    @Builder.Default
    private String status = "OPEN";

    @Column(name = "proposals_count")
    @Builder.Default
    private Integer proposalsCount = 0;

    @Column(name = "created_at")
    @Builder.Default
    private LocalDateTime createdAt = LocalDateTime.now();

    @Column(name = "updated_at")
    @Builder.Default
    private LocalDateTime updatedAt = LocalDateTime.now();
}

