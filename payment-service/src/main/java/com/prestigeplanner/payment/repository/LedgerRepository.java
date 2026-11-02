package com.prestigeplanner.payment.repository;

import com.prestigeplanner.payment.entity.JournalEntry;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * The ledger, both sides. The inserts are native for the same reason the outbox uses native SQL:
 * {@code ON CONFLICT DO NOTHING} is what makes a replay safe, and it has no JPA equivalent.
 *
 * <p>{@code insertEntry} returning 0 is the signal that this idempotency key has already been used, so
 * the caller must not write the lines.
 */
@Repository
@ConditionalOnProperty(name = "prestigeplanner.payment.persistence-enabled", havingValue = "true")
public interface LedgerRepository extends JpaRepository<JournalEntry, UUID> {
    @Modifying
    @Transactional
    @Query(value = "INSERT INTO journal_entries(id,entry_type,reference_type,reference_id,idempotency_key,memo) "
            + "VALUES (:id,:entryType,:referenceType,:referenceId,:idempotencyKey,:memo) "
            + "ON CONFLICT (idempotency_key) DO NOTHING", nativeQuery = true)
    int insertEntry(@Param("id") UUID id, @Param("entryType") String entryType,
                    @Param("referenceType") String referenceType, @Param("referenceId") UUID referenceId,
                    @Param("idempotencyKey") String idempotencyKey, @Param("memo") String memo);

    @Modifying
    @Transactional
    @Query(value = "INSERT INTO journal_lines(id,entry_id,account_code,organizer_id,debit,credit) "
            + "VALUES (:id,:entryId,:accountCode,:organizerId,:debit,:credit)", nativeQuery = true)
    int insertLine(@Param("id") UUID id, @Param("entryId") UUID entryId,
                   @Param("accountCode") String accountCode, @Param("organizerId") UUID organizerId,
                   @Param("debit") BigDecimal debit, @Param("credit") BigDecimal credit);

    /**
     * Credit minus debit: the net movement of one account for one organizer. No rows means never posted,
     * i.e. zero.
     *
     * <p>This is the balance only for accounts that hold theirs on the credit side — the liabilities,
     * which is what this service posts to when it owes somebody money. For an asset such as
     * {@code CASH_AT_PROVIDER} the balance is the negation of this number, so that one needs its own
     * query with the sides the other way round; do not call this and flip the sign at the call site.
     */
    @Query(value = "SELECT COALESCE(SUM(credit) - SUM(debit), 0) FROM journal_lines "
            + "WHERE account_code=:accountCode AND organizer_id=:organizerId", nativeQuery = true)
    BigDecimal netCredit(@Param("accountCode") String accountCode, @Param("organizerId") UUID organizerId);
}
