package com.prestigeplanner.payment.repository;

import com.prestigeplanner.payment.entity.EscrowHold;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.jpa.repository.JpaRepository;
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

    Optional<EscrowHold> findByRegistrationId(UUID registrationId);

    List<EscrowHold> findByStatusOrderByHeldAtDesc(String status);

    @Query(value = "SELECT h.id FROM escrow_holds h JOIN payment_authorizations a "
            + "ON a.registration_id=h.registration_id WHERE a.event_id=:eventId AND h.status='HELD' "
            + "ORDER BY h.id", nativeQuery = true)
    List<UUID> findHeldIdsByEventId(@Param("eventId") UUID eventId);

    /**
     * The conditional status keeps a second release from writing a second carve-out: the update matches
     * only while the hold is still HELD, so the caller has the same guarantee in SQL that it has in Java.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Transactional
    @Query(value = "UPDATE escrow_holds SET status='RELEASED',fee_amount=:fee,net_amount=:net,"
            + "released_at=now(),updated_at=now() WHERE id=:id AND status='HELD'", nativeQuery = true)
    int markReleased(@Param("id") UUID id, @Param("fee") BigDecimal fee, @Param("net") BigDecimal net);

    @Modifying
    @Transactional
    @Query(value = "INSERT INTO escrow_transitions(id,hold_id,from_status,to_status,actor_id,reason,journal_entry_id) "
            + "VALUES (:id,:holdId,:fromStatus,:toStatus,:actorId,:reason,:journalEntryId)", nativeQuery = true)
    int insertTransition(@Param("id") UUID id, @Param("holdId") UUID holdId,
                         @Param("fromStatus") String fromStatus, @Param("toStatus") String toStatus,
                         @Param("actorId") UUID actorId, @Param("reason") String reason,
                         @Param("journalEntryId") UUID journalEntryId);
}
