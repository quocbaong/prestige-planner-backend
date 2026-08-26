package com.prestigeplanner.payment.repository;

import com.prestigeplanner.payment.dto.response.WithdrawalResponse;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
@ConditionalOnProperty(name = "prestigeplanner.payment.persistence-enabled", havingValue = "true")
public class WithdrawalRepository {
    private static final String SELECT_RESPONSE = """
            SELECT id,amount,bank_name,bank_account,account_owner,status,note,requested_at,processed_at,created_at
            FROM withdrawal_requests
            """;

    private final JdbcTemplate db;

    public WithdrawalRepository(JdbcTemplate db) {
        this.db = db;
    }

    public void save(UUID id, UUID organizerId, BigDecimal amount, String bankAccount,
                     String bankName, String accountOwner) {
        db.update("INSERT INTO withdrawal_requests(id,organizer_id,amount,bank_account,bank_name,account_owner) VALUES (?,?,?,?,?,?)",
                id, organizerId, amount, bankAccount, bankName, accountOwner);
    }

    public Optional<WithdrawalResponse> findById(UUID id) {
        return query(SELECT_RESPONSE + " WHERE id=? ORDER BY created_at DESC", id).stream().findFirst();
    }

    public Optional<WithdrawalSnapshot> findSnapshotById(UUID id) {
        return db.query("""
                        SELECT id,organizer_id,amount,bank_name,bank_account,account_owner,status
                        FROM withdrawal_requests WHERE id=?
                        """,
                rs -> rs.next() ? Optional.of(new WithdrawalSnapshot(
                        rs.getObject("id", UUID.class), rs.getObject("organizer_id", UUID.class),
                        rs.getBigDecimal("amount"), rs.getString("bank_name"),
                        rs.getString("bank_account"), rs.getString("account_owner"),
                        rs.getString("status"))) : Optional.empty(), id);
    }

    public boolean process(UUID id, UUID processorId, String status, String adminNote) {
        return db.update("""
                        UPDATE withdrawal_requests
                        SET status=?,admin_note=?,note=?,processed_by=?,processed_at=now(),updated_at=now()
                        WHERE id=? AND status IN ('PENDING','PROCESSING')
                        """, status, adminNote, adminNote, processorId, id) == 1;
    }

    public List<WithdrawalResponse> findByOrganizer(UUID organizerId) {
        return query(SELECT_RESPONSE + " WHERE organizer_id=? ORDER BY created_at DESC", organizerId);
    }

    public List<WithdrawalResponse> findAll() {
        return query(SELECT_RESPONSE + " ORDER BY created_at DESC");
    }

    public BigDecimal pendingAmount(UUID organizerId) {
        return money(db.queryForObject("SELECT COALESCE(SUM(amount),0) FROM withdrawal_requests WHERE organizer_id=? AND status IN ('PENDING','PROCESSING')",
                BigDecimal.class, organizerId));
    }

    public BigDecimal pendingAmount() {
        return money(db.queryForObject("SELECT COALESCE(SUM(amount),0) FROM withdrawal_requests WHERE status IN ('PENDING','PROCESSING')",
                BigDecimal.class));
    }

    private List<WithdrawalResponse> query(String sql, Object... args) {
        return db.query(sql, (rs, row) -> WithdrawalResponse.builder()
                .id(rs.getObject("id", UUID.class)).amount(rs.getBigDecimal("amount"))
                .bankName(rs.getString("bank_name")).bankAccount(rs.getString("bank_account"))
                .accountOwner(rs.getString("account_owner")).status(rs.getString("status"))
                .note(rs.getString("note")).requestedAt(instant(rs.getTimestamp("requested_at")))
                .processedAt(instant(rs.getTimestamp("processed_at")))
                .createdAt(instant(rs.getTimestamp("created_at"))).build(), args);
    }

    private static BigDecimal money(BigDecimal value) {
        return value == null ? BigDecimal.ZERO.setScale(2) : value;
    }

    private static Instant instant(Timestamp value) {
        return value == null ? null : value.toInstant();
    }

    public record WithdrawalSnapshot(UUID id, UUID organizerId, BigDecimal amount,
                                     String bankName, String bankAccount, String accountOwner,
                                     String status) {}
}
