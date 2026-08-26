package com.prestigeplanner.payment.repository;

import com.prestigeplanner.payment.entity.OrganizerFinanceBalance;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;

@Repository
@ConditionalOnProperty(name = "prestigeplanner.payment.persistence-enabled", havingValue = "true")
public class OrganizerFinanceBalanceRepository {
    private final JdbcTemplate db;

    public OrganizerFinanceBalanceRepository(JdbcTemplate db) {
        this.db = db;
    }

    public void increment(UUID organizerId, BigDecimal amount) {
        int updated = db.update("UPDATE organizer_finance_balances SET total_revenue=total_revenue+?,available_balance=available_balance+?,calculated_at=now() WHERE organizer_id=?",
                amount, amount, organizerId);
        if (updated != 1) {
            throw new IllegalStateException("Balance projection missing for organizer " + organizerId);
        }
    }

    public Optional<OrganizerFinanceBalance> findByOrganizer(UUID organizerId) {
        return db.query("SELECT total_revenue,available_balance FROM organizer_finance_balances WHERE organizer_id=?",
                rs -> rs.next()
                        ? Optional.of(new OrganizerFinanceBalance(organizerId, money(rs.getBigDecimal(1)), money(rs.getBigDecimal(2))))
                        : Optional.empty(), organizerId);
    }

    public Optional<BigDecimal> decrementIfSufficient(UUID organizerId, BigDecimal amount) {
        return db.query("UPDATE organizer_finance_balances SET available_balance=available_balance-?,calculated_at=now() "
                        + "WHERE organizer_id=? AND available_balance >= ? RETURNING available_balance",
                rs -> rs.next() ? Optional.ofNullable(rs.getBigDecimal(1)) : Optional.empty(),
                amount, organizerId, amount);
    }

    public void restoreAvailable(UUID organizerId, BigDecimal amount) {
        int updated = db.update("UPDATE organizer_finance_balances "
                        + "SET available_balance=available_balance+?,calculated_at=now() WHERE organizer_id=?",
                amount, organizerId);
        if (updated != 1) {
            throw new IllegalStateException("Balance projection missing for organizer " + organizerId);
        }
    }

    private static BigDecimal money(BigDecimal value) {
        return value == null ? BigDecimal.ZERO.setScale(2) : value;
    }
}
