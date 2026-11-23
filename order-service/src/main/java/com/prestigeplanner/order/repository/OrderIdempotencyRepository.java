package com.prestigeplanner.order.repository;

import com.prestigeplanner.order.entity.OrderIdempotency;
import com.prestigeplanner.order.entity.OrderIdempotencyId;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;
import java.util.UUID;

@Repository
public interface OrderIdempotencyRepository
        extends JpaRepository<OrderIdempotency, OrderIdempotencyId> {
    Optional<OrderIdempotency> findByAttendeeIdAndIdempotencyKey(UUID attendeeId, String idempotencyKey);

    @Modifying
    @Transactional
    @Query(value = """
            insert into order_idempotency(attendee_id, idempotency_key, request_hash, status)
            values (:attendeeId, :idempotencyKey, :requestHash, 'IN_PROGRESS')
            on conflict (attendee_id, idempotency_key) do nothing
            """, nativeQuery = true)
    int insertIfAbsent(
            @Param("attendeeId") UUID attendeeId,
            @Param("idempotencyKey") String idempotencyKey,
            @Param("requestHash") String requestHash);

    @Modifying
    @Transactional
    @Query(value = """
            update order_idempotency
               set registration_id = :registrationId, updated_at = now()
             where attendee_id = :attendeeId and idempotency_key = :idempotencyKey
            """, nativeQuery = true)
    int attachRegistration(
            @Param("attendeeId") UUID attendeeId,
            @Param("idempotencyKey") String idempotencyKey,
            @Param("registrationId") UUID registrationId);

    @Modifying
    @Transactional
    @Query(value = """
            update order_idempotency
               set status = :status, updated_at = now()
             where attendee_id = :attendeeId and idempotency_key = :idempotencyKey
            """, nativeQuery = true)
    int updateStatus(
            @Param("attendeeId") UUID attendeeId,
            @Param("idempotencyKey") String idempotencyKey,
            @Param("status") String status);

    @Modifying
    @Transactional
    @Query(value = "delete from order_idempotency where registration_id = :registrationId", nativeQuery = true)
    int releaseClaim(@Param("registrationId") UUID registrationId);
}
