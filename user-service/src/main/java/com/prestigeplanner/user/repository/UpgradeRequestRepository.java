package com.prestigeplanner.user.repository;

import com.prestigeplanner.user.entity.UpgradeRequest;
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

public interface UpgradeRequestRepository extends JpaRepository<UpgradeRequest, UUID> {
    Optional<UpgradeRequest> findFirstByUserIdOrderByCreatedAtDesc(UUID userId);
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from UpgradeRequest r where r.id = :id and r.userId = :userId")
    Optional<UpgradeRequest> findOwnedForUpdate(@Param("id") UUID id, @Param("userId") UUID userId);
    boolean existsByUserIdAndStatusIn(UUID userId, java.util.Collection<String> statuses);
    Page<UpgradeRequest> findByStatus(String status, Pageable pageable);
    @Query(value = "select r as request, u.email as email, u.role as role from UpgradeRequest r join UserProfile u on u.id = r.userId where (:status is null or r.status = :status) order by r.createdAt asc, r.id asc",
            countQuery = "select count(r) from UpgradeRequest r join UserProfile u on u.id = r.userId where (:status is null or r.status = :status)")
    Page<AdminView> findAdminViews(@Param("status") String status, Pageable pageable);
    @Query("select r as request, u.email as email, u.role as role from UpgradeRequest r join UserProfile u on u.id = r.userId where r.id = :id")
    Optional<AdminView> findAdminView(@Param("id") UUID id);
    interface AdminView {
        UpgradeRequest getRequest();
        String getEmail();
        String getRole();
    }
    Optional<UpgradeRequest> findFirstByUserIdAndTargetRoleAndStatusInOrderByReviewedAtDesc(UUID userId, String targetRole, java.util.Collection<String> statuses);

    @Modifying
    @Transactional
    @Query("update UpgradeRequest r set r.status = 'APPROVING', r.reviewedBy = :reviewer, r.reviewedAt = :now, r.updatedAt = :now where r.id = :id and r.status = 'PENDING'")
    int beginApproval(@Param("id") UUID id, @Param("reviewer") UUID reviewer, @Param("now") Instant now);

    @Modifying
    @Transactional
    @Query("update UpgradeRequest r set r.status = 'APPROVED', r.updatedAt = CURRENT_TIMESTAMP where r.id = :id and r.status = 'APPROVING'")
    int finishApproval(@Param("id") UUID id);

    @Modifying
    @Transactional
    @Query("update UpgradeRequest r set r.status = 'PENDING', r.reviewedBy = null, r.reviewedAt = null, r.updatedAt = CURRENT_TIMESTAMP where r.id = :id and r.status = 'APPROVING'")
    int revertApprovingToPending(@Param("id") UUID id);

    @Modifying
    @Transactional
    @Query("update UpgradeRequest r set r.status = 'REJECTED', r.reviewedBy = :reviewer, r.adminNote = :note, r.reviewedAt = :now, r.updatedAt = :now where r.id = :id and r.status = 'PENDING'")
    int rejectPending(@Param("id") UUID id, @Param("reviewer") UUID reviewer, @Param("note") String note, @Param("now") Instant now);

    @Modifying
    @Transactional
    @Query("update UpgradeRequest r set r.status = 'WITHDRAWN', r.withdrawnAt = :now, r.updatedAt = :now where r.id = :id and r.userId = :userId and r.status = 'PENDING'")
    int withdrawPending(@Param("id") UUID id, @Param("userId") UUID userId, @Param("now") Instant now);

    @Modifying
    @Transactional
    @Query("update UpgradeRequest r set r.targetRole = :targetRole, r.entityType = :entityType, r.legalName = :legalName, r.taxCode = :taxCode, r.representativeName = :representativeName, r.phone = :phone, r.address = :address, r.portfolioUrl = :portfolioUrl, r.capability = :capability, r.bankName = :bankName, r.bankAccountNumber = :bankAccountNumber, r.bankAccountName = :bankAccountName, r.documentKey = :documentKey, r.documentName = :documentName, r.documentContentType = :documentContentType, r.documentSize = :documentSize, r.updatedAt = :now where r.id = :id and r.userId = :userId and r.status = 'PENDING'")
    int updatePendingFields(@Param("id") UUID id, @Param("userId") UUID userId,
            @Param("targetRole") String targetRole,
            @Param("entityType") String entityType,
            @Param("legalName") String legalName,
            @Param("taxCode") String taxCode,
            @Param("representativeName") String representativeName,
            @Param("phone") String phone,
            @Param("address") String address,
            @Param("portfolioUrl") String portfolioUrl,
            @Param("capability") String capability,
            @Param("bankName") String bankName,
            @Param("bankAccountNumber") String bankAccountNumber,
            @Param("bankAccountName") String bankAccountName,
            @Param("documentKey") String documentKey,
            @Param("documentName") String documentName,
            @Param("documentContentType") String documentContentType,
            @Param("documentSize") long documentSize, @Param("now") Instant now);
}
