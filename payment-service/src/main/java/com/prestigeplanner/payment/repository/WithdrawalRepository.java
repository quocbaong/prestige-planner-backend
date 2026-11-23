package com.prestigeplanner.payment.repository;

import com.prestigeplanner.payment.dto.response.WithdrawalResponse;
import com.prestigeplanner.payment.entity.Withdrawal;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
@ConditionalOnProperty(name = "prestigeplanner.payment.persistence-enabled", havingValue = "true")
public interface WithdrawalRepository extends JpaRepository<Withdrawal, UUID> {
    @Modifying
    @Transactional
    @Query(value = "INSERT INTO withdrawal_requests(id,organizer_id,amount,bank_account,bank_name,account_owner) "
            + "VALUES (:id,:organizerId,:amount,:bankAccount,:bankName,:accountOwner)", nativeQuery = true)
    int save(@Param("id") UUID id, @Param("organizerId") UUID organizerId, @Param("amount") BigDecimal amount,
             @Param("bankAccount") String bankAccount, @Param("bankName") String bankName,
             @Param("accountOwner") String accountOwner);

    default Optional<WithdrawalResponse> findResponseById(UUID id) {
        return findById(id).map(WithdrawalRepository::response);
    }

    default Optional<WithdrawalSnapshot> findSnapshotById(UUID id) {
        return findById(id).map(w -> new WithdrawalSnapshot(w.getId(), w.getOrganizerId(), w.getAmount(),
                w.getBankName(), w.getBankAccount(), w.getAccountOwner(), w.getStatus(), w.getPayeeType()));
    }

    @Query(value = "SELECT EXISTS (SELECT 1 FROM withdrawal_proofs WHERE withdrawal_id = :id)", nativeQuery = true)
    boolean hasProof(@Param("id") UUID id);

    @Modifying
    @Transactional
    @Query(value = """
            UPDATE withdrawal_requests
            SET status='PROCESSING',admin_note=:adminNote,note=:adminNote,
                processing_by=:processorId,processing_started_at=now(),updated_at=now()
            WHERE id=:id AND status='PENDING'
            """, nativeQuery = true)
    int startProcessingRow(@Param("id") UUID id, @Param("processorId") UUID processorId,
                           @Param("adminNote") String adminNote);

    default boolean startProcessing(UUID id, UUID processorId, String adminNote) {
        return startProcessingRow(id, processorId, adminNote) == 1;
    }

    @Modifying
    @Transactional
    @Query(value = """
            UPDATE withdrawal_requests
            SET status='COMPLETED',admin_note=:adminNote,note=:adminNote,processed_by=:processorId,
                processed_at=now(),transfer_reference=:transferReference,paid_at=:paidAt,updated_at=now()
            WHERE id=:id AND status='PROCESSING'
              AND EXISTS (SELECT 1 FROM withdrawal_proofs p WHERE p.withdrawal_id = :id)
            """, nativeQuery = true)
    int completeRow(@Param("id") UUID id, @Param("processorId") UUID processorId,
                    @Param("adminNote") String adminNote, @Param("transferReference") String transferReference,
                    @Param("paidAt") Instant paidAt);

    default boolean complete(UUID id, UUID processorId, String adminNote, String transferReference,
                             Instant paidAt) {
        return completeRow(id, processorId, adminNote, transferReference, paidAt) == 1;
    }

    @Modifying
    @Transactional
    @Query(value = """
            UPDATE withdrawal_requests
            SET status='REJECTED',admin_note=:adminNote,note=:adminNote,processed_by=:processorId,
                processed_at=now(),updated_at=now()
            WHERE id=:id AND status IN ('PENDING','PROCESSING')
            """, nativeQuery = true)
    int rejectRow(@Param("id") UUID id, @Param("processorId") UUID processorId,
                  @Param("adminNote") String adminNote);

    default boolean reject(UUID id, UUID processorId, String adminNote) {
        return rejectRow(id, processorId, adminNote) == 1;
    }

    default List<WithdrawalResponse> findByOrganizer(UUID organizerId) {
        return findByOrganizerIdAndPayeeTypeOrderByCreatedAtDesc(organizerId, "ORGANIZER").stream().map(WithdrawalRepository::response).toList();
    }

    default List<WithdrawalResponse> findAllResponses() {
        return findAllByOrderByCreatedAtDesc().stream().map(WithdrawalRepository::response).toList();
    }

    List<Withdrawal> findByOrganizerIdOrderByCreatedAtDesc(UUID organizerId);
    List<Withdrawal> findAllByOrderByCreatedAtDesc();
    List<Withdrawal> findByOrganizerIdAndPayeeTypeOrderByCreatedAtDesc(UUID organizerId, String payeeType);

    default List<WithdrawalResponse> findByVendor(UUID vendorId) {
        return findByOrganizerIdAndPayeeTypeOrderByCreatedAtDesc(vendorId, "VENDOR").stream()
                .map(WithdrawalRepository::response).toList();
    }

    @Query("select count(w) from Withdrawal w where w.organizerId=:vendorId and w.payeeType='VENDOR' and w.status not in ('COMPLETED','REJECTED')")
    long countVendorOpenObligations(@Param("vendorId") UUID vendorId);

    @Query("select coalesce(sum(w.amount),0) from Withdrawal w where w.organizerId=:vendorId and w.payeeType='VENDOR' and w.status in ('PENDING','PROCESSING')")
    BigDecimal vendorPendingAmount(@Param("vendorId") UUID vendorId);

    @Query("select count(w) from Withdrawal w where w.organizerId = :organizerId and w.payeeType = 'ORGANIZER' "
            + "and w.status not in ('COMPLETED','REJECTED')")
    long countOpenObligations(@Param("organizerId") UUID organizerId);

    @Query("select coalesce(sum(w.amount), 0) from Withdrawal w where w.organizerId = :organizerId and w.payeeType = 'ORGANIZER' "
            + "and w.status in ('PENDING','PROCESSING')")
    BigDecimal pendingAmount(@Param("organizerId") UUID organizerId);

    @Query("select coalesce(sum(w.amount), 0) from Withdrawal w where w.status in ('PENDING','PROCESSING')")
    BigDecimal pendingAmount();

    private static WithdrawalResponse response(Withdrawal w) {
        return WithdrawalResponse.builder().id(w.getId()).payeeType(w.getPayeeType()).payeeId(w.getOrganizerId()).amount(w.getAmount()).bankName(w.getBankName())
                .bankAccount(w.getBankAccount()).accountOwner(w.getAccountOwner()).status(w.getStatus())
                .note(w.getNote()).transferReference(w.getTransferReference()).hasProof(w.isHasProof())
                .requestedAt(w.getRequestedAt()).processingStartedAt(w.getProcessingStartedAt())
                .processedAt(w.getProcessedAt()).paidAt(w.getPaidAt())
                .createdAt(w.getCreatedAt()).build();
    }

    record WithdrawalSnapshot(UUID id, UUID organizerId, BigDecimal amount,
                              String bankName, String bankAccount, String accountOwner,
                              String status, String payeeType) {
        public WithdrawalSnapshot(UUID id, UUID organizerId, BigDecimal amount,
                                  String bankName, String bankAccount, String accountOwner, String status) {
            this(id, organizerId, amount, bankName, bankAccount, accountOwner, status, "ORGANIZER");
        }
    }
}
