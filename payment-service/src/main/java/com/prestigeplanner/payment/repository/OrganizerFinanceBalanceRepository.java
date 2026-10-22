package com.prestigeplanner.payment.repository;

import com.prestigeplanner.payment.entity.OrganizerFinanceBalance;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;

/**
 * The projection the finance screens read. Since the ledger arrived it is a copy, not the authority:
 * every method here mirrors a posting that {@link com.prestigeplanner.payment.service.JournalService}
 * already wrote, in the same transaction, and the whole table can be rebuilt by replaying the journal.
 *
 * <p>{@code decrementIfSufficient} is the one method that does real work beyond mirroring: its
 * conditional UPDATE takes the row lock that keeps two concurrent withdrawal requests from both
 * passing the balance check. Do not turn it into a plain read.
 */
@Repository
@ConditionalOnProperty(name = "prestigeplanner.payment.persistence-enabled", havingValue = "true")
public interface OrganizerFinanceBalanceRepository extends JpaRepository<OrganizerFinanceBalance, UUID> {
    @Modifying
    @Transactional
    @Query(value = """
            INSERT INTO organizer_finance_balances(organizer_id,total_revenue,available_balance)
            SELECT :organizerId, 0, 0
            WHERE NOT EXISTS (SELECT 1 FROM transactions WHERE organizer_id=:organizerId AND status='SUCCESS')
              AND NOT EXISTS (SELECT 1 FROM withdrawal_requests WHERE organizer_id=:organizerId)
            ON CONFLICT (organizer_id) DO NOTHING
            """, nativeQuery = true)
    int initializeForFirstSale(@Param("organizerId") UUID organizerId);

    default Optional<OrganizerFinanceBalance> findByOrganizer(UUID organizerId) {
        return findById(organizerId);
    }

    @Modifying
    @Transactional
    @Query(value = "UPDATE organizer_finance_balances SET total_revenue=total_revenue+:amount, "
            + "available_balance=available_balance+:amount,calculated_at=now() WHERE organizer_id=:organizerId", nativeQuery = true)
    int incrementRow(@Param("organizerId") UUID organizerId, @Param("amount") BigDecimal amount);

    default void increment(UUID organizerId, BigDecimal amount) {
        if (incrementRow(organizerId, amount) != 1) {
            throw new IllegalStateException("Balance projection missing for organizer " + organizerId);
        }
    }

    /**
     * Revenue that has been taken but is still escrowed: the all-time counter moves, the withdrawable
     * balance does not. This is the whole point of the hold -- the organizer can see the sale and cannot
     * spend it until an admin releases it.
     */
    @Modifying
    @Transactional
    @Query(value = "UPDATE organizer_finance_balances SET total_revenue=total_revenue+:amount,calculated_at=now() "
            + "WHERE organizer_id=:organizerId", nativeQuery = true)
    int recordRevenueRow(@Param("organizerId") UUID organizerId, @Param("amount") BigDecimal amount);

    default void recordRevenue(UUID organizerId, BigDecimal amount) {
        if (recordRevenueRow(organizerId, amount) != 1) {
            throw new IllegalStateException("Balance projection missing for organizer " + organizerId);
        }
    }

    @Modifying
    @Transactional
    @Query(value = "UPDATE organizer_finance_balances SET available_balance=available_balance-:amount,calculated_at=now() "
            + "WHERE organizer_id=:organizerId AND available_balance >= :amount", nativeQuery = true)
    int decrementRow(@Param("organizerId") UUID organizerId, @Param("amount") BigDecimal amount);

    default Optional<BigDecimal> decrementIfSufficient(UUID organizerId, BigDecimal amount) {
        return decrementRow(organizerId, amount) == 1 ? findById(organizerId).map(OrganizerFinanceBalance::getAvailableBalance) : Optional.empty();
    }

    @Modifying
    @Transactional
    @Query(value = "UPDATE organizer_finance_balances SET available_balance=available_balance+:amount,calculated_at=now() "
            + "WHERE organizer_id=:organizerId", nativeQuery = true)
    int restoreRow(@Param("organizerId") UUID organizerId, @Param("amount") BigDecimal amount);

    default void restoreAvailable(UUID organizerId, BigDecimal amount) {
        if (restoreRow(organizerId, amount) != 1) {
            throw new IllegalStateException("Balance projection missing for organizer " + organizerId);
        }
    }
}
