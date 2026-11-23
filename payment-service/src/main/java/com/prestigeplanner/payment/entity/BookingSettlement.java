package com.prestigeplanner.payment.entity;

import jakarta.persistence.*;
import lombok.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "booking_settlements")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class BookingSettlement {
    @Id @Column(name = "booking_id") private String bookingId;
    @Column(name = "event_id") private UUID eventId;
    @Column(name = "organizer_id") private UUID organizerId;
    @Column(name = "vendor_id") private UUID vendorId;
    @Column(name = "outcome") private String outcome;
    @Column(name = "deposit_amount") private BigDecimal depositAmount;
    @Column(name = "remainder_amount") private BigDecimal remainderAmount;
    @Column(name = "taken_from_tickets") private BigDecimal takenFromTickets;
    @Column(name = "shortfall_amount") private BigDecimal shortfallAmount;
    @Column(name = "fee_amount") private BigDecimal feeAmount;
    @Column(name = "net_amount") private BigDecimal netAmount;
    @Column(name = "shortfall_paid_at") private Instant shortfallPaidAt;
    @Column(name = "last_reminded_at") private Instant lastRemindedAt;
    @Column(name = "settled_at") private Instant settledAt;
    @Builder.Default
    @Column(name = "created_at") private Instant createdAt = Instant.now();
}
