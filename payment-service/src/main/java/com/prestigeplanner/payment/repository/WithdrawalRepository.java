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
                w.getBankName(), w.getBankAccount(), w.getAccountOwner(), w.getStatus()));
    }

    @Modifying
    @Transactional
    @Query(value = """
            UPDATE withdrawal_requests
            SET status=:status,admin_note=:adminNote,note=:adminNote,processed_by=:processorId,
                processed_at=now(),updated_at=now()
            WHERE id=:id AND status IN ('PENDING','PROCESSING')
            """, nativeQuery = true)
    int processRow(@Param("id") UUID id, @Param("processorId") UUID processorId,
                   @Param("status") String status, @Param("adminNote") String adminNote);

    default boolean process(UUID id, UUID processorId, String status, String adminNote) {
        return processRow(id, processorId, status, adminNote) == 1;
    }

    default List<WithdrawalResponse> findByOrganizer(UUID organizerId) {
        return findByOrganizerIdOrderByCreatedAtDesc(organizerId).stream().map(WithdrawalRepository::response).toList();
    }

    default List<WithdrawalResponse> findAllResponses() {
        return findAllByOrderByCreatedAtDesc().stream().map(WithdrawalRepository::response).toList();
    }

    List<Withdrawal> findByOrganizerIdOrderByCreatedAtDesc(UUID organizerId);
    List<Withdrawal> findAllByOrderByCreatedAtDesc();

    @Query("select coalesce(sum(w.amount), 0) from Withdrawal w where w.organizerId = :organizerId "
            + "and w.status in ('PENDING','PROCESSING')")
    BigDecimal pendingAmount(@Param("organizerId") UUID organizerId);

    @Query("select coalesce(sum(w.amount), 0) from Withdrawal w where w.status in ('PENDING','PROCESSING')")
    BigDecimal pendingAmount();

    private static WithdrawalResponse response(Withdrawal w) {
        return WithdrawalResponse.builder().id(w.getId()).amount(w.getAmount()).bankName(w.getBankName())
                .bankAccount(w.getBankAccount()).accountOwner(w.getAccountOwner()).status(w.getStatus())
                .note(w.getNote()).requestedAt(w.getRequestedAt()).processedAt(w.getProcessedAt())
                .createdAt(w.getCreatedAt()).build();
    }

    record WithdrawalSnapshot(UUID id, UUID organizerId, BigDecimal amount,
                              String bankName, String bankAccount, String accountOwner,
                              String status) {}
}
