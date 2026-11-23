package com.prestigeplanner.payment.service;

import com.prestigeplanner.payment.entity.LedgerAccount;
import com.prestigeplanner.payment.repository.LedgerRepository;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/**
 * The only reader and writer of the ledger. Every entry is checked for balance before a single row is
 * written, and the {@code idempotency_key} unique index is what turns a replay into a no-op rather than
 * a double posting.
 *
 * <p>A malformed posting is {@link IllegalArgumentException} (the caller built it wrong). An entry that
 * does not balance is {@link IllegalStateException}, because by then the money rule itself is broken
 * and the honest answer at the HTTP boundary is 500, not 400.
 */
@Service
@ConditionalOnProperty(name = "prestigeplanner.payment.persistence-enabled", havingValue = "true")
public class JournalService {
    private final LedgerRepository ledger;

    public JournalService(LedgerRepository ledger) {
        this.ledger = ledger;
    }

    /**
     * One side of one account movement. Exactly one of {@code debit} and {@code credit} is positive;
     * the other is zero. {@code organizerId} is null on platform-level legs.
     */
    public record Posting(LedgerAccount account, UUID organizerId, BigDecimal debit, BigDecimal credit) {
        public static Posting debit(LedgerAccount account, UUID organizerId, BigDecimal amount) {
            return new Posting(account, organizerId, amount, BigDecimal.ZERO);
        }

        public static Posting credit(LedgerAccount account, UUID organizerId, BigDecimal amount) {
            return new Posting(account, organizerId, BigDecimal.ZERO, amount);
        }
    }

    /**
     * @return true when this call posted the entry, false when {@code idempotencyKey} was already used
     */
    @Transactional
    public boolean post(String entryType, String referenceType, UUID referenceId, String idempotencyKey,
                        String memo, List<Posting> postings) {
        return postEntry(entryType, referenceType, referenceId, idempotencyKey, memo, postings) != null;
    }

    /**
     * The same posting, returning the id of the entry it wrote. The escrow audit row has to name the
     * entry that moved the money, and the id is generated here, so a caller cannot recover it afterwards.
     *
     * @return the entry id, or null when {@code idempotencyKey} was already used and nothing was written
     */
    @Transactional
    public UUID postEntry(String entryType, String referenceType, UUID referenceId, String idempotencyKey,
                          String memo, List<Posting> postings) {
        requireBalanced(postings);
        UUID entryId = UUID.randomUUID();
        if (ledger.insertEntry(entryId, entryType, referenceType, referenceId, idempotencyKey, memo) == 0) {
            return null;
        }
        for (Posting posting : postings) {
            ledger.insertLine(UUID.randomUUID(), entryId, posting.account().name(), posting.organizerId(),
                    posting.debit(), posting.credit());
        }
        return entryId;
    }

    /**
     * The money still owed to one organizer: the net credit on their {@code ORGANIZER_PAYABLE} account.
     * This is the number the finance screen calls the available balance, and the projection column is
     * only a copy of it.
     *
     * <p>Deliberately named for the question, not for the query. A general-purpose "balance of account
     * X" would be a trap, because an asset's balance runs the opposite way to a liability's and the
     * caller cannot see which it asked for.
     */
    @Transactional(readOnly = true)
    public BigDecimal organizerPayable(UUID organizerId) {
        return ledger.netCredit(LedgerAccount.ORGANIZER_PAYABLE.name(), organizerId);
    }

    @Transactional(readOnly = true)
    public BigDecimal vendorPayable(UUID vendorId) {
        return ledger.netCredit(LedgerAccount.VENDOR_PAYABLE.name(), vendorId);
    }

    private void requireBalanced(List<Posting> postings) {
        if (postings == null || postings.isEmpty()) {
            throw new IllegalArgumentException("A journal entry needs at least one line");
        }
        BigDecimal debits = BigDecimal.ZERO;
        BigDecimal credits = BigDecimal.ZERO;
        for (Posting posting : postings) {
            if (posting.account() == null) {
                throw new IllegalArgumentException("Journal line is missing an account");
            }
            BigDecimal debit = requireAmount(posting.debit(), "debit");
            BigDecimal credit = requireAmount(posting.credit(), "credit");
            if ((debit.signum() > 0) == (credit.signum() > 0)) {
                throw new IllegalArgumentException("Journal line on " + posting.account()
                        + " must move exactly one side, got debit=" + debit + " credit=" + credit);
            }
            debits = debits.add(debit);
            credits = credits.add(credit);
        }
        if (debits.compareTo(credits) != 0) {
            throw new IllegalStateException("Journal entry does not balance: debits=" + debits
                    + " credits=" + credits);
        }
    }

    private BigDecimal requireAmount(BigDecimal amount, String side) {
        if (amount == null || amount.signum() < 0) {
            throw new IllegalArgumentException("Journal " + side + " must be zero or positive, got " + amount);
        }
        return amount;
    }
}
