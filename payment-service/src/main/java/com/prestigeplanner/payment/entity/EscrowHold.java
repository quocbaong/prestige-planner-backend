package com.prestigeplanner.payment.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * One registration's money, frozen between the verified payment and the admin's release. The row is
 * written natively (the insert has to tolerate a replayed capture), so this mapping exists for reading
 * the status the state machine guards on -- and {@code ddl-auto=validate} checks it against V7 at boot,
 * which is what keeps the two from drifting while money is moving.
 */
@Entity
@Table(name = "escrow_holds")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class EscrowHold {
    @Id private UUID id;
    @Column(name = "registration_id", nullable = false, unique = true) private UUID registrationId;
    @Column(name = "organizer_id", nullable = false) private UUID organizerId;
    @Builder.Default
    @Column(nullable = false, length = 30) private String purpose = "TICKET_ORDER";
    @Builder.Default
    @Column(name = "payee_type", nullable = false, length = 20) private String payeeType = "ORGANIZER";
    @Column(name = "vendor_id") private UUID vendorId;
    @Column(name = "booking_id", length = 64) private String bookingId;
    @Column(name = "payment_kind", length = 20) private String paymentKind;
    private BigDecimal amount;
    @Column(name = "fee_amount") private BigDecimal feeAmount;
    @Column(name = "net_amount") private BigDecimal netAmount;
    @Builder.Default
    @Column(name = "consumed_amount", nullable = false, precision = 19, scale = 2) private BigDecimal consumedAmount = BigDecimal.ZERO;
    private String status;
    @Column(name = "held_at") private Instant heldAt;
    @Column(name = "released_at") private Instant releasedAt;
    @Column(name = "updated_at") private Instant updatedAt;
}
