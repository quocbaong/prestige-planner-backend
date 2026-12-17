package com.prestigeplanner.payment.repository;

import com.prestigeplanner.payment.entity.EscrowHold;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * The hold and its audit trail. Native for the same reason the ledger is: {@code ON CONFLICT DO NOTHING}
 * is what makes a replayed capture safe, and it has no JPA equivalent. The transition insert is here
 * rather than in a repository of its own because nothing reads that table except the audit query -- it
 * is written once per state change and never loaded as an aggregate.
 */
@Repository
@ConditionalOnProperty(name = "prestigeplanner.payment.persistence-enabled", havingValue = "true")
public interface EscrowHoldRepository extends JpaRepository<EscrowHold, UUID> {
    @Query(value = "SELECT * FROM escrow_holds WHERE id=:id FOR UPDATE", nativeQuery = true)
    Optional<EscrowHold> lockById(@Param("id") UUID id);

    @Query(value = "SELECT * FROM escrow_holds WHERE purpose='SERVICE_BOOKING' AND status=:status ORDER BY held_at DESC", nativeQuery = true)
    List<EscrowHold> findBookingRefunds(@Param("status") String status);

    @Query(value = """
            SELECT * FROM escrow_holds
            WHERE purpose='SERVICE_BOOKING' AND status=:status
            ORDER BY held_at DESC, id DESC
            """, countQuery = """
            SELECT COUNT(*) FROM escrow_holds
            WHERE purpose='SERVICE_BOOKING' AND status=:status
            """, nativeQuery = true)
    Page<EscrowHold> findBookingEscrowHolds(@Param("status") String status, Pageable pageable);

    @Query(value = """
            SELECT COALESCE(SUM(GREATEST(0, amount - COALESCE(consumed_amount, 0))), 0)
            FROM escrow_holds WHERE purpose=:purpose AND status=:status
            """, nativeQuery = true)
    BigDecimal sumRemainingByPurposeAndStatus(@Param("purpose") String purpose, @Param("status") String status);

    @Query(value = "SELECT COUNT(*) FROM escrow_holds WHERE purpose=:purpose AND status=:status", nativeQuery = true)
    long countByPurposeAndStatus(@Param("purpose") String purpose, @Param("status") String status);

    interface RefundTransition {
        String getReason();
        java.time.Instant getOccurredAt();
    }

    @Query(value = "SELECT reason, occurred_at AS \"occurredAt\" FROM escrow_transitions WHERE hold_id=:id AND to_status=:status ORDER BY occurred_at DESC LIMIT 1", nativeQuery = true)
    Optional<RefundTransition> findRefundTransition(@Param("id") UUID id, @Param("status") String status);

    /** Returns 0 when this registration already has a hold, which is how a replayed capture is ignored. */
    @Modifying
    @Transactional
    @Query(value = "INSERT INTO escrow_holds(id,registration_id,organizer_id,amount,status) "
            + "VALUES (:id,:registrationId,:organizerId,:amount,'HELD') "
            + "ON CONFLICT (registration_id) DO NOTHING", nativeQuery = true)
    int insertIfNew(@Param("id") UUID id, @Param("registrationId") UUID registrationId,
                    @Param("organizerId") UUID organizerId, @Param("amount") BigDecimal amount);

    @Modifying
    @Query(value = "INSERT INTO escrow_holds(id,registration_id,organizer_id,amount,status,purpose,payee_type,vendor_id,booking_id,payment_kind) "
            + "VALUES (:id,:registrationId,:organizerId,:amount,'HELD','SERVICE_BOOKING','VENDOR',:vendorId,:bookingId,'DEPOSIT') "
            + "ON CONFLICT (registration_id) DO NOTHING", nativeQuery = true)
    int insertBookingIfNew(@Param("id") UUID id, @Param("registrationId") UUID registrationId,
            @Param("organizerId") UUID organizerId, @Param("amount") BigDecimal amount,
            @Param("vendorId") UUID vendorId, @Param("bookingId") String bookingId);

    @Query(value = "SELECT COUNT(*) FROM escrow_holds WHERE organizer_id=:organizerId "
            + "AND status IN ('HELD','REFUND_PENDING')", nativeQuery = true)
    long countOpenObligations(@Param("organizerId") UUID organizerId);

    @Query(value = "SELECT COUNT(*) FROM escrow_holds WHERE vendor_id=:vendorId "
            + "AND purpose='SERVICE_BOOKING' AND status IN ('HELD','REFUND_PENDING')", nativeQuery = true)
    long countVendorOpenObligations(@Param("vendorId") UUID vendorId);

    Optional<EscrowHold> findByRegistrationId(UUID registrationId);

    List<EscrowHold> findByStatusOrderByHeldAtDesc(String status);

    @Query(value = "SELECT h.id FROM escrow_holds h JOIN payment_authorizations a "
            + "ON a.registration_id=h.registration_id WHERE a.event_id=:eventId AND h.status='HELD' AND h.purpose='TICKET_ORDER' "
            + "ORDER BY h.id", nativeQuery = true)
    List<UUID> findHeldIdsByEventId(@Param("eventId") UUID eventId);

    @Query(value = "SELECT EXISTS (SELECT 1 FROM escrow_holds h JOIN payment_authorizations a "
            + "ON a.registration_id=h.registration_id WHERE a.event_id=:eventId "
            + "AND h.purpose='SERVICE_BOOKING' AND h.payment_kind='DEPOSIT' AND h.status='HELD')", nativeQuery = true)
    boolean hasHeldBookingDeposit(@Param("eventId") UUID eventId);

    @Query(value = "SELECT * FROM escrow_holds WHERE purpose='SERVICE_BOOKING' AND payment_kind='DEPOSIT' AND status='HELD' ORDER BY held_at,id", nativeQuery = true)
    List<EscrowHold> findHeldBookingDeposits();

    @Query(value = "SELECT * FROM escrow_holds WHERE registration_id=:paymentId FOR UPDATE", nativeQuery = true)
    Optional<EscrowHold> lockByPaymentId(@Param("paymentId") UUID paymentId);

    @Query(value = "SELECT h.* FROM escrow_holds h JOIN payment_authorizations a ON a.registration_id=h.registration_id "
            + "WHERE a.event_id=:eventId AND h.organizer_id=:organizerId AND h.purpose='TICKET_ORDER' AND h.status='HELD' "
            + "ORDER BY h.held_at,h.id FOR UPDATE OF h", nativeQuery = true)
    List<EscrowHold> lockHeldTickets(@Param("eventId") UUID eventId, @Param("organizerId") UUID organizerId);

    @Modifying(flushAutomatically = true)
    @Query(value = "UPDATE escrow_holds SET consumed_amount=consumed_amount+:amount,updated_at=now() "
            + "WHERE id=:id AND status='HELD' AND consumed_amount=:previous AND consumed_amount+:amount<=:limit", nativeQuery = true)
    int consume(@Param("id") UUID id, @Param("amount") BigDecimal amount,
                @Param("previous") BigDecimal previous, @Param("limit") BigDecimal limit);

    interface EventEscrowSummary {
        UUID getEventId();
        String getOrganizerId();
        long getOrganizerCount();
        long getHoldCount();
        BigDecimal getAmount();
        default BigDecimal getConsumedAmount() { return BigDecimal.ZERO; }
        BigDecimal getFeeAmount();
        BigDecimal getNetAmount();
    }

    @Query(value = """
            SELECT a.event_id AS "eventId", MIN(CAST(h.organizer_id AS text)) AS "organizerId",
                   COUNT(DISTINCT h.organizer_id) AS "organizerCount", COUNT(*) AS "holdCount",
                   SUM(h.amount) AS "amount",
                   SUM(COALESCE(h.consumed_amount, 0)) AS "consumedAmount",
                   SUM(CASE WHEN h.status='RELEASED' THEN h.fee_amount
                       ELSE LEAST(GREATEST(0, h.amount - h.consumed_amount), ROUND(h.amount * :rate / 100, 2)) END) AS "feeAmount",
                   SUM(CASE WHEN h.status='RELEASED' THEN h.net_amount ELSE
                       GREATEST(0, h.amount - LEAST(h.amount, ROUND(h.amount * :rate / 100, 2)) - h.consumed_amount) END) AS "netAmount"
            FROM escrow_holds h LEFT JOIN payment_authorizations a ON a.registration_id=h.registration_id
            WHERE h.purpose='TICKET_ORDER' AND h.status=:status GROUP BY a.event_id ORDER BY a.event_id NULLS LAST
            """, countQuery = """
            SELECT COUNT(*) FROM (SELECT a.event_id FROM escrow_holds h
                LEFT JOIN payment_authorizations a ON a.registration_id=h.registration_id
                WHERE h.purpose='TICKET_ORDER' AND h.status=:status GROUP BY a.event_id) grouped
            """, nativeQuery = true)
    Page<EventEscrowSummary> summarizeByEvent(@Param("status") String status, @Param("rate") BigDecimal rate, Pageable pageable);

    @Query(value = """
            SELECT h.* FROM escrow_holds h LEFT JOIN payment_authorizations a ON a.registration_id=h.registration_id
            WHERE h.purpose='TICKET_ORDER' AND h.status=:status AND a.event_id=:eventId
            ORDER BY h.held_at DESC, h.id DESC
            """, countQuery = """
            SELECT COUNT(*) FROM escrow_holds h LEFT JOIN payment_authorizations a ON a.registration_id=h.registration_id
            WHERE h.purpose='TICKET_ORDER' AND h.status=:status AND a.event_id=:eventId
            """, nativeQuery = true)
    Page<EscrowHold> findEventHolds(@Param("status") String status, @Param("eventId") UUID eventId, Pageable pageable);

    @Query(value = """
            SELECT h.* FROM escrow_holds h LEFT JOIN payment_authorizations a ON a.registration_id=h.registration_id
            WHERE h.purpose='TICKET_ORDER' AND h.status=:status AND a.event_id IS NULL ORDER BY h.held_at DESC, h.id DESC
            """, countQuery = """
            SELECT COUNT(*) FROM escrow_holds h LEFT JOIN payment_authorizations a ON a.registration_id=h.registration_id
            WHERE h.purpose='TICKET_ORDER' AND h.status=:status AND a.event_id IS NULL
            """, nativeQuery = true)
    Page<EscrowHold> findUnidentifiedHolds(@Param("status") String status, Pageable pageable);

    /**
     * The conditional status keeps a second release from writing a second carve-out: the update matches
     * only while the hold is still HELD, so the caller has the same guarantee in SQL that it has in Java.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Transactional
    @Query(value = "UPDATE escrow_holds SET status='RELEASED',fee_amount=:fee,net_amount=:net,"
            + "released_at=now(),updated_at=now() WHERE id=:id AND status='HELD'", nativeQuery = true)
    int markReleased(@Param("id") UUID id, @Param("fee") BigDecimal fee, @Param("net") BigDecimal net);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(value = "UPDATE escrow_holds SET status='RELEASED',fee_amount=:fee,net_amount=:net,"
            + "released_at=now(),updated_at=now() WHERE id=:id AND status='HELD' AND consumed_amount=:consumed AND consumed_amount < amount AND NOT EXISTS "
            + "(SELECT 1 FROM payment_authorizations ta JOIN payment_authorizations ba ON ba.event_id=ta.event_id "
            + "JOIN escrow_holds bh ON bh.registration_id=ba.registration_id WHERE ta.registration_id=escrow_holds.registration_id "
            + "AND bh.purpose='SERVICE_BOOKING' AND bh.payment_kind='DEPOSIT' AND bh.status='HELD')", nativeQuery = true)
    int markTicketReleased(@Param("id") UUID id, @Param("fee") BigDecimal fee, @Param("net") BigDecimal net,
                           @Param("consumed") BigDecimal consumed);

    /** A hold that is owed back to the attendee leaves HELD, so no release can match it any more. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Transactional
    @Query(value = "UPDATE escrow_holds SET status='REFUND_PENDING',updated_at=now() WHERE id=:id AND status='HELD' AND consumed_amount=0",
            nativeQuery = true)
    int markRefundPending(@Param("id") UUID id);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Transactional
    @Query(value = "UPDATE escrow_holds SET status='REFUNDED',updated_at=now() "
            + "WHERE id=:id AND status IN ('HELD','REFUND_PENDING') AND consumed_amount=0", nativeQuery = true)
    int markRefunded(@Param("id") UUID id);

    @Modifying
    @Transactional
    @Query(value = "INSERT INTO escrow_transitions(id,hold_id,from_status,to_status,actor_id,reason,journal_entry_id) "
            + "VALUES (:id,:holdId,:fromStatus,:toStatus,:actorId,:reason,:journalEntryId)", nativeQuery = true)
    int insertTransition(@Param("id") UUID id, @Param("holdId") UUID holdId,
                         @Param("fromStatus") String fromStatus, @Param("toStatus") String toStatus,
                         @Param("actorId") UUID actorId, @Param("reason") String reason,
                         @Param("journalEntryId") UUID journalEntryId);
}
