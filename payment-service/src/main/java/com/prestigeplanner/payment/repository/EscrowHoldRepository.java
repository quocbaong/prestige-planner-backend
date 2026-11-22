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
    /** Returns 0 when this registration already has a hold, which is how a replayed capture is ignored. */
    @Modifying
    @Transactional
    @Query(value = "INSERT INTO escrow_holds(id,registration_id,organizer_id,amount,status) "
            + "VALUES (:id,:registrationId,:organizerId,:amount,'HELD') "
            + "ON CONFLICT (registration_id) DO NOTHING", nativeQuery = true)
    int insertIfNew(@Param("id") UUID id, @Param("registrationId") UUID registrationId,
                    @Param("organizerId") UUID organizerId, @Param("amount") BigDecimal amount);

    @Query(value = "SELECT COUNT(*) FROM escrow_holds WHERE organizer_id=:organizerId "
            + "AND status IN ('HELD','REFUND_PENDING')", nativeQuery = true)
    long countOpenObligations(@Param("organizerId") UUID organizerId);

    Optional<EscrowHold> findByRegistrationId(UUID registrationId);

    List<EscrowHold> findByStatusOrderByHeldAtDesc(String status);

    @Query(value = "SELECT h.id FROM escrow_holds h JOIN payment_authorizations a "
            + "ON a.registration_id=h.registration_id WHERE a.event_id=:eventId AND h.status='HELD' "
            + "ORDER BY h.id", nativeQuery = true)
    List<UUID> findHeldIdsByEventId(@Param("eventId") UUID eventId);

    interface EventEscrowSummary {
        UUID getEventId();
        String getOrganizerId();
        long getOrganizerCount();
        long getHoldCount();
        BigDecimal getAmount();
        BigDecimal getFeeAmount();
    }

    @Query(value = """
            SELECT a.event_id AS "eventId", MIN(CAST(h.organizer_id AS text)) AS "organizerId",
                   COUNT(DISTINCT h.organizer_id) AS "organizerCount", COUNT(*) AS "holdCount",
                   SUM(h.amount) AS "amount",
                   SUM(CASE WHEN h.status='RELEASED' THEN h.fee_amount
                       ELSE LEAST(h.amount, ROUND(h.amount * :rate / 100, 2)) END) AS "feeAmount"
            FROM escrow_holds h LEFT JOIN payment_authorizations a ON a.registration_id=h.registration_id
            WHERE h.status=:status GROUP BY a.event_id ORDER BY a.event_id NULLS LAST
            """, countQuery = """
            SELECT COUNT(*) FROM (SELECT a.event_id FROM escrow_holds h
                LEFT JOIN payment_authorizations a ON a.registration_id=h.registration_id
                WHERE h.status=:status GROUP BY a.event_id) grouped
            """, nativeQuery = true)
    Page<EventEscrowSummary> summarizeByEvent(@Param("status") String status, @Param("rate") BigDecimal rate, Pageable pageable);

    @Query(value = """
            SELECT h.* FROM escrow_holds h LEFT JOIN payment_authorizations a ON a.registration_id=h.registration_id
            WHERE h.status=:status AND a.event_id=:eventId
            ORDER BY h.held_at DESC, h.id DESC
            """, countQuery = """
            SELECT COUNT(*) FROM escrow_holds h LEFT JOIN payment_authorizations a ON a.registration_id=h.registration_id
            WHERE h.status=:status AND a.event_id=:eventId
            """, nativeQuery = true)
    Page<EscrowHold> findEventHolds(@Param("status") String status, @Param("eventId") UUID eventId, Pageable pageable);

    @Query(value = """
            SELECT h.* FROM escrow_holds h LEFT JOIN payment_authorizations a ON a.registration_id=h.registration_id
            WHERE h.status=:status AND a.event_id IS NULL ORDER BY h.held_at DESC, h.id DESC
            """, countQuery = """
            SELECT COUNT(*) FROM escrow_holds h LEFT JOIN payment_authorizations a ON a.registration_id=h.registration_id
            WHERE h.status=:status AND a.event_id IS NULL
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

    /** A hold that is owed back to the attendee leaves HELD, so no release can match it any more. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Transactional
    @Query(value = "UPDATE escrow_holds SET status='REFUND_PENDING',updated_at=now() WHERE id=:id AND status='HELD'",
            nativeQuery = true)
    int markRefundPending(@Param("id") UUID id);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Transactional
    @Query(value = "UPDATE escrow_holds SET status='REFUNDED',updated_at=now() "
            + "WHERE id=:id AND status IN ('HELD','REFUND_PENDING')", nativeQuery = true)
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
