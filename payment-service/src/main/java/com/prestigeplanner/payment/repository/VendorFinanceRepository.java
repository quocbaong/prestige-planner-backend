package com.prestigeplanner.payment.repository;

import com.prestigeplanner.payment.dto.response.TransactionResponse;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@ConditionalOnProperty(name = "prestigeplanner.payment.persistence-enabled", havingValue = "true")
public class VendorFinanceRepository {
    private final JdbcTemplate jdbc;

    public VendorFinanceRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    // Rejected withdrawals restore a payable but do not earn revenue a second time.
    public BigDecimal earnedNet(UUID vendorId) {
        return jdbc.queryForObject("""
                SELECT coalesce(sum(l.credit),0) FROM journal_lines l
                JOIN journal_entries e ON e.id=l.entry_id
                WHERE l.account_code='VENDOR_PAYABLE' AND l.organizer_id=?
                  AND e.reference_type <> 'WITHDRAWAL'
                """, BigDecimal.class, vendorId);
    }

    public BigDecimal refunds(UUID vendorId) {
        return jdbc.queryForObject("""
                SELECT coalesce(sum(t.amount),0) FROM transactions t
                WHERE t.type='REFUND' AND t.status='SUCCESS' AND EXISTS (
                  SELECT 1 FROM payment_authorizations a WHERE a.vendor_id=? AND a.purpose='SERVICE_BOOKING'
                    AND (a.registration_id=t.registration_id OR cast(a.registration_id as text)=t.reference))
                """, BigDecimal.class, vendorId);
    }

    public List<TransactionResponse> transactions(UUID vendorId) {
        return jdbc.query("""
                SELECT t.id,t.event_id,t.event_title,t.user_name,t.user_email,t.amount,t.fee,
                       CASE WHEN t.type IN ('TICKET_SALE','BOOKING_DEPOSIT','BOOKING_SHORTFALL')
                            THEN a.payment_kind ELSE t.type END AS type,
                       t.status,t.payment_method,t.description,t.created_at
                FROM transactions t JOIN payment_authorizations a
                  ON (a.registration_id=t.registration_id OR cast(a.registration_id as text)=t.reference)
                WHERE a.vendor_id=? AND a.purpose='SERVICE_BOOKING'
                UNION ALL
                SELECT w.id,NULL,NULL,NULL,NULL,w.amount,0,'WITHDRAWAL',w.status,'BANK_TRANSFER',
                       'R\u00fat ti\u1ec1n v\u1ec1 ng\u00e2n h\u00e0ng',w.created_at
                FROM withdrawal_requests w WHERE w.organizer_id=? AND w.payee_type='VENDOR'
                UNION ALL
                SELECT cast(md5('vendor-remainder:' || s.booking_id) as uuid),s.event_id,NULL,NULL,NULL,
                       s.taken_from_tickets,0,'REMAINDER','SUCCESS','TICKET_REVENUE',
                       'Thanh to\u00e1n ph\u1ea7n c\u00f2n l\u1ea1i booking ' || s.booking_id,s.settled_at
                FROM booking_settlements s
                WHERE s.vendor_id=? AND s.settled_at IS NOT NULL AND s.taken_from_tickets>0
                UNION ALL
                SELECT f.id,NULL,NULL,NULL,NULL,f.credit,0,'PLATFORM_FEE','SUCCESS',NULL,e.memo,f.created_at
                FROM journal_lines f JOIN journal_entries e ON e.id=f.entry_id
                WHERE f.account_code='PLATFORM_FEE_REVENUE' AND f.credit>0
                  AND EXISTS (SELECT 1 FROM journal_lines v WHERE v.entry_id=e.id
                    AND v.account_code='VENDOR_PAYABLE' AND v.organizer_id=?)
                  AND NOT EXISTS (SELECT 1 FROM transactions t WHERE t.type='PLATFORM_FEE'
                    AND (t.reference=cast(e.reference_id as text) OR EXISTS (
                      SELECT 1 FROM escrow_holds h WHERE h.id=e.reference_id
                        AND t.reference=cast(h.registration_id as text))))
                ORDER BY created_at DESC
                """, (rs, row) -> new TransactionResponse(rs.getObject("id", UUID.class),
                rs.getObject("event_id", UUID.class), rs.getString("event_title"), rs.getString("user_name"),
                rs.getString("user_email"), rs.getBigDecimal("amount"), rs.getBigDecimal("fee"),
                rs.getString("type"), rs.getString("status"), rs.getString("payment_method"),
                rs.getString("description"), rs.getTimestamp("created_at").toInstant()),
                vendorId, vendorId, vendorId, vendorId);
    }
}
