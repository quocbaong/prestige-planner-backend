package com.prestigeplanner.user.repository;

import com.prestigeplanner.user.entity.RoleRevocationRequest;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface RoleRevocationRequestRepository extends JpaRepository<RoleRevocationRequest, UUID> {
    Optional<RoleRevocationRequest> findFirstByUserIdOrderByCreatedAtDesc(UUID userId);
    boolean existsByUserIdAndStatusIn(UUID userId, java.util.Collection<String> statuses);
    Page<RoleRevocationRequest> findByStatus(String status, Pageable pageable);

    @Modifying
    @Transactional
    @Query("update RoleRevocationRequest r set r.status = 'APPROVING', r.reviewedBy = :reviewer, r.reviewedAt = :now, r.updatedAt = :now where r.id = :id and r.status = 'PENDING'")
    int beginApproval(@Param("id") UUID id, @Param("reviewer") UUID reviewer, @Param("now") Instant now);

    @Modifying
    @Transactional
    @Query("update RoleRevocationRequest r set r.status = 'APPROVED', r.updatedAt = CURRENT_TIMESTAMP where r.id = :id and r.status = 'APPROVING'")
    int finishApproval(@Param("id") UUID id);

    @Modifying
    @Transactional
    @Query("update RoleRevocationRequest r set r.status = 'PENDING', r.reviewedBy = null, r.reviewedAt = null, r.updatedAt = CURRENT_TIMESTAMP where r.id = :id and r.status = 'APPROVING'")
    int revertApprovingToPending(@Param("id") UUID id);

    @Modifying
    @Transactional
    @Query("update RoleRevocationRequest r set r.status = 'REJECTED', r.reviewedBy = :reviewer, r.adminNote = :note, r.reviewedAt = :now, r.updatedAt = :now where r.id = :id and r.status = 'PENDING'")
    int rejectPending(@Param("id") UUID id, @Param("reviewer") UUID reviewer, @Param("note") String note, @Param("now") Instant now);

    @Modifying
    @Transactional
    @Query("update RoleRevocationRequest r set r.status = 'WITHDRAWN', r.updatedAt = :now where r.id = :id and r.userId = :userId and r.status = 'PENDING'")
    int withdrawPending(@Param("id") UUID id, @Param("userId") UUID userId, @Param("now") Instant now);

    @Modifying
    @Transactional
    @Query("update RoleRevocationRequest r set r.reason = :reason, r.updatedAt = :now where r.id = :id and r.userId = :userId and r.status = 'PENDING'")
    int updatePendingFields(@Param("id") UUID id, @Param("userId") UUID userId, @Param("reason") String reason, @Param("now") Instant now);
}
