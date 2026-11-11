package com.prestigeplanner.order.repository;

import com.prestigeplanner.order.entity.RefundRequest;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

@Repository
public interface RefundRequestRepository extends JpaRepository<RefundRequest, UUID> {
    /**
     * A payment.succeeded event can be delivered more than once, and both the attendee cancel path and
     * the cleanup job can discover the same late payment. One work item per registration is enough.
     */
    @Modifying
    @Transactional
    @Query(value = """
            INSERT INTO refund_requests(id,registration_id,amount,reason,status,created_at)
            VALUES (:id,:registrationId,:amount,:reason,'REQUIRED',now())
            ON CONFLICT (registration_id) DO NOTHING
            """, nativeQuery = true)
    int insertIfAbsent(@Param("id") UUID id, @Param("registrationId") UUID registrationId,
                       @Param("amount") BigDecimal amount, @Param("reason") String reason);

    List<RefundRequest> findByStatusOrderByCreatedAtAsc(String status);

    List<RefundRequest> findAllByOrderByCreatedAtAsc();

    /**
     * The conditional update is the concurrency boundary: two admins can click resolve at the same
     * time, but only one of them moves the row out of {@code REQUIRED}.
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Transactional
    @Query(value = """
            UPDATE refund_requests
               SET status='RESOLVED', resolved_at=now(), resolved_by=:resolvedBy,
                   resolution_note=:resolutionNote
             WHERE id=:id AND status='REQUIRED'
            """, nativeQuery = true)
    int resolveIfRequired(@Param("id") UUID id, @Param("resolvedBy") UUID resolvedBy,
                          @Param("resolutionNote") String resolutionNote);
}
