package com.prestigeplanner.payment.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Entity
@Table(name = "payment_authorizations")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PaymentAuthorization {
    @Id private UUID id;
    @Column(name = "registration_id", nullable = false, unique = true) private UUID registrationId;
    @Column(name = "user_id") private UUID userId;
    @Column(name = "event_id") private UUID eventId;
    @Builder.Default
    @Column(nullable = false, length = 30) private String purpose = "TICKET_ORDER";
    @Builder.Default
    @Column(name = "payee_type", nullable = false, length = 20) private String payeeType = "ORGANIZER";
    @Column(name = "vendor_id") private UUID vendorId;
    @Column(name = "booking_id", length = 64) private String bookingId;
    @Column(name = "payment_kind", length = 20) private String paymentKind;
    private BigDecimal amount;
    private String currency;
    private String provider;
    private String status;
    @Column(name = "payment_url") private String paymentUrl;
    /** The gateway's own id for this payment; it is the only thing its webhook can quote back. */
    @Column(name = "provider_order_code") private String providerOrderCode;
    private String message;
    /** Transfer instructions shown by the platform's checkout page instead of the hosted PayOS page. */
    @Column(name = "qr_code") private String qrCode;
    @Column(name = "account_number") private String accountNumber;
    @Column(name = "account_name") private String accountName;
    @Column(name = "bank_bin") private String bankBin;
    @Column(name = "payment_description") private String paymentDescription;
    @Column(name = "payment_expires_at") private Instant paymentExpiresAt;
    @Column(name = "created_at") private Instant createdAt;
    @Column(name = "updated_at") private Instant updatedAt;
    /**
     * The number of post-terminal reconciliation attempts. It drives the retry cadence; it is not a
     * business limit until the gateway has given a definitive answer.
     */
    @Column(name = "reconciliation_attempts", nullable = false)
    private int reconciliationAttempts;
    /** The next time the gateway should be asked again; null means "ask on the next pass". */
    @Column(name = "next_reconciliation_at")
    private Instant nextReconciliationAt;
    /**
     * Set only when reconciliation reached a definitive conclusion: no money was taken, or the money
     * was settled and any refund obligation was handed to order-service. A terminal status alone does
     * not set this.
     */
    @Column(name = "reconciled_at")
    private Instant reconciledAt;

    @PrePersist
    void onCreate() {
        Instant now = Instant.now();
        if (currency == null) currency = "VND";
        // provider is deliberately not defaulted: the column is NOT NULL precisely so that no payment can be
        // recorded against a gateway that did not handle it. Today the row is written by
        // PaymentAuthorizationRepository.upsert, which takes the name as a parameter, and the router throws
        // before that call when the name matches nothing -- so a null here means a code path nobody expected,
        // and inventing a provider name would hide it in the reconciliation record.
        if (status == null) status = "PENDING";
        if (createdAt == null) createdAt = now;
        if (updatedAt == null) updatedAt = now;
        if (reconciliationAttempts < 0) reconciliationAttempts = 0;
    }

    @PreUpdate
    void onUpdate() { updatedAt = Instant.now(); }
}
