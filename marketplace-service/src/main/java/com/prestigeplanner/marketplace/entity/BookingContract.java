package com.prestigeplanner.marketplace.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;

@Entity
@Table(name = "booking_contracts")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class BookingContract {

    @Id
    @Column(name = "booking_id", nullable = false, unique = true, length = 64)
    private String bookingId;

    @Column(name = "contract_number", nullable = false, length = 64)
    private String contractNumber;

    /**
     * DRAFT, PARTIALLY_SIGNED, SIGNED
     */
    @Builder.Default
    @Column(name = "contract_status", nullable = false, length = 32)
    private String contractStatus = "DRAFT";

    @Column(name = "scope_of_work", columnDefinition = "TEXT")
    private String scopeOfWork;

    @Column(name = "terms_summary", columnDefinition = "TEXT")
    private String termsSummary;

    @Column(name = "quoted_price")
    private Long quotedPrice;

    @Column(name = "deposit_amount")
    private Long depositAmount;

    @Column(name = "remainder_amount")
    private Long remainderAmount;

    @Column(name = "contract_hash", length = 64)
    private String contractHash;

    @Builder.Default
    @Column(name = "organizer_signed", nullable = false)
    private Boolean organizerSigned = false;

    @Column(name = "organizer_signed_by", length = 255)
    private String organizerSignedBy;

    @Column(name = "organizer_signed_at")
    private Instant organizerSignedAt;

    @Column(name = "organizer_signature", columnDefinition = "TEXT")
    private String organizerSignature;

    @Column(name = "organizer_ip", length = 64)
    private String organizerIp;

    @Builder.Default
    @Column(name = "vendor_signed", nullable = false)
    private Boolean vendorSigned = false;

    @Column(name = "vendor_signed_by", length = 255)
    private String vendorSignedBy;

    @Column(name = "vendor_signed_at")
    private Instant vendorSignedAt;

    @Column(name = "vendor_signature", columnDefinition = "TEXT")
    private String vendorSignature;

    @Column(name = "vendor_ip", length = 64)
    private String vendorIp;

    @Column(name = "created_at")
    private Instant createdAt;

    @Column(name = "updated_at")
    private Instant updatedAt;
}
