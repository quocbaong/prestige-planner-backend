package com.prestigeplanner.marketplace.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;

@Entity
@Table(name = "booking_site_surveys")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class BookingSiteSurvey {

    @Id
    @Column(name = "booking_id", nullable = false, unique = true, length = 64)
    private String bookingId;

    @Builder.Default
    @Column(name = "requires_survey", nullable = false)
    private Boolean requiresSurvey = true;

    /**
     * PENDING, SUBMITTED, REVISION_NEEDED, CONFIRMED, SKIPPED
     */
    @Builder.Default
    @Column(name = "survey_status", nullable = false, length = 32)
    private String surveyStatus = "PENDING";

    @Column(name = "venue_type", length = 32)
    private String venueType;

    @Column(name = "dimensions", length = 255)
    private String dimensions;

    @Column(name = "power_supply", length = 255)
    private String powerSupply;

    @Column(name = "access_logistics", length = 500)
    private String accessLogistics;

    @Column(name = "setup_time", length = 128)
    private String setupTime;

    @Column(name = "teardown_time", length = 128)
    private String teardownTime;

    @Column(name = "technical_notes", columnDefinition = "TEXT")
    private String technicalNotes;

    @Column(name = "evidence_images", columnDefinition = "TEXT")
    private String evidenceImages;

    @Column(name = "vendor_note", columnDefinition = "TEXT")
    private String vendorNote;

    @Column(name = "submitted_by", length = 64)
    private String submittedBy;

    @Column(name = "submitted_at")
    private Instant submittedAt;

    @Column(name = "confirmed_by", length = 64)
    private String confirmedBy;

    @Column(name = "confirmed_at")
    private Instant confirmedAt;

    @Column(name = "updated_at")
    private Instant updatedAt;
}
