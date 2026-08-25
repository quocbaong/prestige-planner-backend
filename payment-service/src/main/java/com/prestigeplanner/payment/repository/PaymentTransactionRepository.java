package com.prestigeplanner.payment.repository;

import com.prestigeplanner.payment.dto.response.TransactionResponse;
import com.prestigeplanner.payment.entity.PendingTransaction;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Repository
@ConditionalOnProperty(name = "prestigeplanner.payment.persistence-enabled", havingValue = "true")
public class PaymentTransactionRepository {
    private static final String SELECT_RESPONSE = """
            SELECT id,event_id,event_title,user_name,user_email,amount,fee,type,status,payment_method,description,created_at
            FROM transactions
            """;

    private final JdbcTemplate db;

    public PaymentTransactionRepository(JdbcTemplate db) {
        this.db = db;
    }

    public void savePending(UUID id, UUID userId, UUID organizerId, UUID eventId,
                            UUID registrationId, BigDecimal amount, String description) {
        db.update("""
                INSERT INTO transactions(id,user_id,organizer_id,event_id,registration_id,type,status,amount,description)
                VALUES (?,?,?,?,?,'TICKET_SALE','PENDING',?,?)
                ON CONFLICT (registration_id) DO UPDATE SET amount=excluded.amount,description=excluded.description,updated_at=now()
                """, id, userId, organizerId, eventId, registrationId, amount, description);
    }

    public PendingTransaction findPending(UUID registrationId) {
        return db.query("SELECT organizer_id,amount FROM transactions WHERE registration_id=? AND type='TICKET_SALE' AND status='PENDING'",
                rs -> rs.next() ? new PendingTransaction(rs.getObject("organizer_id", UUID.class), rs.getBigDecimal("amount")) : null,
                registrationId);
    }

    public int capture(UUID registrationId) {
        return db.update("UPDATE transactions SET status='SUCCESS',updated_at=now() WHERE registration_id=? AND type='TICKET_SALE' AND status='PENDING'",
                registrationId);
    }

    public BigDecimal successfulAmount(UUID organizerId, String type) {
        return money(db.queryForObject("SELECT COALESCE(SUM(amount),0) FROM transactions WHERE organizer_id=? AND status='SUCCESS' AND type=?",
                BigDecimal.class, organizerId, type));
    }

    public BigDecimal successfulAmount(String type) {
        return money(db.queryForObject("SELECT COALESCE(SUM(amount),0) FROM transactions WHERE status='SUCCESS' AND type=?",
                BigDecimal.class, type));
    }

    public List<TransactionResponse> findByOrganizer(UUID organizerId) {
        return query(SELECT_RESPONSE + " WHERE organizer_id=? ORDER BY created_at DESC", organizerId);
    }

    public List<TransactionResponse> findAll() {
        return query(SELECT_RESPONSE + " ORDER BY created_at DESC");
    }

    public List<Map<String, Object>> metrics(UUID organizerId, String groupBy, boolean ticketSalesOnly) {
        String bucket = switch (groupBy == null ? "month" : groupBy) {
            case "day" -> "date_trunc('day', created_at)";
            case "event" -> "event_id";
            default -> "date_trunc('month', created_at)";
        };
        String typeFilter = ticketSalesOnly ? " AND type='TICKET_SALE'" : "";
        String columns = ticketSalesOnly
                ? "CAST(" + bucket + " AS text) AS \"groupKey\", COALESCE(MAX(event_title),CAST(" + bucket + " AS text)) AS \"groupLabel\"," 
                : bucket + " AS bucket,";
        return db.queryForList("SELECT " + columns
                        + " COALESCE(SUM(amount),0) AS revenue, COUNT(*) AS count FROM transactions"
                        + " WHERE organizer_id=? AND status='SUCCESS'" + typeFilter
                        + " GROUP BY 1 ORDER BY 1", organizerId);
    }

    public long count() {
        return db.queryForObject("SELECT COUNT(*) FROM transactions", Long.class);
    }

    private List<TransactionResponse> query(String sql, Object... args) {
        return db.query(sql, (rs, row) -> TransactionResponse.builder()
                .id(rs.getObject("id", UUID.class)).eventId(rs.getObject("event_id", UUID.class))
                .eventTitle(rs.getString("event_title")).userName(rs.getString("user_name"))
                .userEmail(rs.getString("user_email")).amount(rs.getBigDecimal("amount"))
                .fee(rs.getBigDecimal("fee")).type(rs.getString("type")).status(rs.getString("status"))
                .paymentMethod(rs.getString("payment_method")).description(rs.getString("description"))
                .createdAt(rs.getTimestamp("created_at").toInstant()).build(), args);
    }

    private static BigDecimal money(BigDecimal value) {
        return value == null ? BigDecimal.ZERO.setScale(2) : value;
    }
}
