package com.prestigeplanner.order.repository;

import com.prestigeplanner.order.entity.Registration;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface RegistrationRepository
        extends JpaRepository<Registration, UUID>, RegistrationRepositoryCustom {
    List<Registration> findByAttendeeIdOrderByCreatedAtDesc(UUID attendeeId);

    List<Registration> findByEventIdOrderByCreatedAtDesc(UUID eventId);

    Optional<Registration> findFirstByEventIdAndAttendeeIdAndStatusOrderByConfirmedAtDescIdAsc(
            UUID eventId, UUID attendeeId, String status);

    List<Registration> findByStatusAndCreatedAtBefore(String status, Instant createdAt);

    List<Registration> findByEventIdAndStatusIn(UUID eventId, List<String> statuses);

    /** The admin has returned the money; the booking (confirmed for a cancelled event, or cancelled) ends here. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Transactional
    @Query("update Registration r set r.status = 'REFUNDED', r.updatedAt = :at where r.id = :id and r.status in ('CONFIRMED','CANCELLED')")
    int markRefunded(@Param("id") UUID id, @Param("at") Instant at);

    // Bulk updates bypass managed entities; subsequent fulfillment reads must see the new status.
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Transactional
    @Query("update Registration r set r.status = 'CONFIRMED', r.confirmedAt = :confirmedAt, r.updatedAt = :confirmedAt where r.id = :id and r.status = 'PENDING'")
    int confirm(@Param("id") UUID id, @Param("confirmedAt") Instant confirmedAt);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Transactional
    @Query("update Registration r set r.status = 'CANCELLED', r.cancelledAt = :cancelledAt, r.updatedAt = :cancelledAt where r.id = :id and r.status = 'PENDING'")
    int cancel(@Param("id") UUID id, @Param("cancelledAt") Instant cancelledAt);

    /**
     * The event itself was cancelled, so a confirmed booking ends too. A paid one keeps its refund item and
     * can still move on to REFUNDED, which accepts CANCELLED.
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Transactional
    @Query("update Registration r set r.status = 'CANCELLED', r.cancelledAt = :cancelledAt, r.updatedAt = :cancelledAt where r.id = :id and r.status = 'CONFIRMED'")
    int cancelConfirmed(@Param("id") UUID id, @Param("cancelledAt") Instant cancelledAt);

    @Query(value = """
            select
              count(*) as "registrationCount",
              count(distinct r.attendee_id) as "attendeeCount",
              count(*) filter (where r.status = 'CONFIRMED') as "confirmedCount",
              count(*) filter (where r.status = 'PENDING') as "pendingCount",
              count(*) filter (where r.status = 'CANCELLED') as "cancelledCount",
              count(*) filter (where r.status = 'REFUNDED') as "refundedCount",
              coalesce(sum(r.final_amount) filter (where r.status = 'CONFIRMED'), 0) as "completedAmount",
              coalesce((select sum(i.quantity)
                          from registration_items i
                          join registrations r2 on r2.id = i.registration_id
                         where r2.event_id = :eventId
                           and r2.status = 'CONFIRMED'), 0) as "ticketQuantity"
            from registrations r
           where r.event_id = :eventId
            """, nativeQuery = true)
    OrderMetricsProjection metricsProjection(@Param("eventId") UUID eventId);

    @Query(value = """
            select i.ticket_type_id as "ticketTypeId",
                   coalesce(sum(i.quantity), 0) as "quantity",
                   min(i.unit_price) as "unitPrice",
                   coalesce(sum(i.quantity * i.unit_price), 0) as "amount"
              from registration_items i
              join registrations r on r.id = i.registration_id
             where r.event_id = :eventId
               and r.status = 'CONFIRMED'
             group by i.ticket_type_id
             order by i.ticket_type_id
            """, nativeQuery = true)
    List<OrderItemReportProjection> itemReportProjection(@Param("eventId") UUID eventId);
}
