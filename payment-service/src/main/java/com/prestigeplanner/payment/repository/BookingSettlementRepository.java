package com.prestigeplanner.payment.repository;

import com.prestigeplanner.payment.entity.BookingSettlement;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.math.BigDecimal;
import java.util.UUID;

@ConditionalOnProperty(name = "prestigeplanner.payment.persistence-enabled", havingValue = "true")
public interface BookingSettlementRepository extends JpaRepository<BookingSettlement, String> {
    @Query(value = "SELECT * FROM booking_settlements WHERE shortfall_amount>0 AND ((:status='OPEN' AND shortfall_paid_at IS NULL) OR (:status='PAID' AND shortfall_paid_at IS NOT NULL)) ORDER BY settled_at DESC", nativeQuery = true)
    java.util.List<BookingSettlement> findShortfalls(@Param("status") String status);

    @Query(value = "SELECT booking_id FROM booking_settlements WHERE shortfall_amount>0 AND shortfall_paid_at IS NULL AND settled_at <= now() - interval '24 hours' AND (last_reminded_at IS NULL OR last_reminded_at <= now() - interval '24 hours')", nativeQuery = true)
    java.util.List<String> findDueReminders();

    @Modifying
    @Query(value = "UPDATE booking_settlements SET last_reminded_at=now() WHERE booking_id=:id AND shortfall_amount>0 AND shortfall_paid_at IS NULL AND (last_reminded_at IS NULL OR last_reminded_at <= now() - interval '24 hours') AND settled_at <= now() - interval '24 hours'", nativeQuery = true)
    int claimReminder(@Param("id") String id);

    @Modifying
    @Query(value = "INSERT INTO booking_settlements(booking_id) VALUES (:bookingId) ON CONFLICT DO NOTHING", nativeQuery = true)
    int insertIfNew(@Param("bookingId") String bookingId);

    @Modifying
    @Query(value = "UPDATE booking_settlements SET shortfall_paid_at=now(), fee_amount=fee_amount+:fee, net_amount=net_amount+:net "
            + "WHERE booking_id=:bookingId AND vendor_id=:vendorId AND organizer_id=:organizerId "
            + "AND shortfall_amount=:amount AND settled_at IS NOT NULL AND shortfall_paid_at IS NULL", nativeQuery = true)
    int markShortfallPaid(@Param("bookingId") String bookingId,
                         @Param("vendorId") UUID vendorId,
                         @Param("organizerId") UUID organizerId,
                         @Param("amount") BigDecimal amount,
                         @Param("fee") BigDecimal fee, @Param("net") BigDecimal net);
}
