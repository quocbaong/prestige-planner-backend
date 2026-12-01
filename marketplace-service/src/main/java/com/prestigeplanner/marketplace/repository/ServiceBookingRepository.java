package com.prestigeplanner.marketplace.repository;

import com.prestigeplanner.marketplace.entity.ServiceBooking;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface ServiceBookingRepository extends JpaRepository<ServiceBooking, String> {
    @org.springframework.data.jpa.repository.Modifying(flushAutomatically = true)
    @org.springframework.data.jpa.repository.Query("update ServiceBooking b set b.depositPaymentId = :paymentId where b.id = :id and b.status = 'ACCEPTED' and b.depositPaidAt is null and b.depositPaymentId is null")
    int reserveCancellationDepositId(@org.springframework.data.repository.query.Param("id") String id, @org.springframework.data.repository.query.Param("paymentId") String paymentId);

    @org.springframework.data.jpa.repository.Modifying(clearAutomatically = true, flushAutomatically = true)
    @org.springframework.data.jpa.repository.Query("update ServiceBooking b set b.status = 'CONFIRMED', b.depositPaidAt = :paidAt, b.depositPaymentId = :paymentId where b.id = :id and b.status = 'ACCEPTED' and b.depositPaidAt is null")
    int confirmDeposit(@org.springframework.data.repository.query.Param("id") String id,
                       @org.springframework.data.repository.query.Param("paymentId") String paymentId,
                       @org.springframework.data.repository.query.Param("paidAt") java.time.Instant paidAt);

    @org.springframework.data.jpa.repository.Modifying(clearAutomatically = true, flushAutomatically = true)
    @org.springframework.data.jpa.repository.Query("update ServiceBooking b set b.depositPaidAt = :paidAt, b.depositPaymentId = :paymentId, b.lateDeposit = true where b.id = :id and b.status = 'CANCELLED' and b.depositPaidAt is null")
    int recordLateDeposit(@org.springframework.data.repository.query.Param("id") String id, @org.springframework.data.repository.query.Param("paymentId") String paymentId, @org.springframework.data.repository.query.Param("paidAt") java.time.Instant paidAt);

    @org.springframework.data.jpa.repository.Query("select b from ServiceBooking b where b.status = 'CANCELLED' and ((b.depositPaymentId is not null and b.depositPaidAt is null and (b.depositLinkCancelled is null or b.depositLinkCancelled = false)) or (b.shortfallPaymentId is not null and b.shortfallPaidAt is null and (b.shortfallLinkCancelled is null or b.shortfallLinkCancelled = false)))")
    List<ServiceBooking> cancelledWithOpenLinks();

    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.data.jpa.repository.Query("update ServiceBooking b set b.depositLinkCancelled = true where b.id = :id and b.depositPaymentId = :paymentId")
    int markDepositLinkCancelled(@org.springframework.data.repository.query.Param("id") String id, @org.springframework.data.repository.query.Param("paymentId") String paymentId);

    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.data.jpa.repository.Query("update ServiceBooking b set b.shortfallLinkCancelled = true where b.id = :id and b.shortfallPaymentId = :paymentId")
    int markShortfallLinkCancelled(@org.springframework.data.repository.query.Param("id") String id, @org.springframework.data.repository.query.Param("paymentId") String paymentId);

    @org.springframework.data.jpa.repository.Modifying(clearAutomatically = true, flushAutomatically = true)
    @org.springframework.data.jpa.repository.Query("update ServiceBooking b set b.shortfallPaidAt = :paidAt, b.shortfallPaymentId = :paymentId where b.id = :id and b.shortfallPaidAt is null and b.shortfallAmount > 0")
    int recordShortfallPaid(@org.springframework.data.repository.query.Param("id") String id,
                            @org.springframework.data.repository.query.Param("paymentId") String paymentId,
                            @org.springframework.data.repository.query.Param("paidAt") java.time.Instant paidAt);
    @org.springframework.data.jpa.repository.Query("select count(b) from ServiceBooking b where b.organizerId = :userId and (b.status is null or (b.status not in ('CANCELLED', 'REFUNDED') and (b.status <> 'WORK_ACCEPTED' or b.settledAt is null)))")
    long countOpenByOrganizerId(@org.springframework.data.repository.query.Param("userId") String userId);

    @org.springframework.data.jpa.repository.Query("select count(b) from ServiceBooking b where b.vendorId = :userId and (b.status is null or (b.status not in ('CANCELLED', 'REFUNDED') and (b.status <> 'WORK_ACCEPTED' or b.settledAt is null)))")
    long countOpenByVendorId(@org.springframework.data.repository.query.Param("userId") String userId);

    @org.springframework.data.jpa.repository.Modifying(clearAutomatically = true, flushAutomatically = true)
    @org.springframework.data.jpa.repository.Query("update ServiceBooking b set b.status = 'CANCELLED', b.cancelledBy = 'EVENT', b.cancelledAt = coalesce(b.cancelledAt, :cancelledAt) where b.eventId = :eventId and b.status in ('REQUESTED', 'ACCEPTED', 'CONFIRMED', 'IN_PROGRESS')")
    int cancelForEvent(@org.springframework.data.repository.query.Param("eventId") String eventId,
                       @org.springframework.data.repository.query.Param("cancelledAt") java.time.Instant cancelledAt);

    @org.springframework.data.jpa.repository.Query("select b from ServiceBooking b where b.status in ('CONFIRMED','IN_PROGRESS') and b.eventEndAt < :now")
    List<ServiceBooking> completionCandidates(@org.springframework.data.repository.query.Param("now") java.time.Instant now);
    @org.springframework.data.jpa.repository.Query("select b from ServiceBooking b where b.status in ('REQUESTED','ACCEPTED') and (b.eventStartAt is null or b.eventStartAt <= :now)")
    List<ServiceBooking> expiryCandidates(@org.springframework.data.repository.query.Param("now") java.time.Instant now);
    @org.springframework.data.jpa.repository.Query("select b from ServiceBooking b where b.status = 'COMPLETED' and b.acceptanceDeadline < :now")
    List<ServiceBooking> acceptanceCandidates(@org.springframework.data.repository.query.Param("now") java.time.Instant now);

    @org.springframework.data.jpa.repository.Modifying(clearAutomatically = true, flushAutomatically = true)
    @org.springframework.data.jpa.repository.Query("update ServiceBooking b set b.status = 'COMPLETED', b.completedAt = :now, b.acceptanceDeadline = :deadline where b.id = :id and b.status in ('CONFIRMED','IN_PROGRESS')")
    int complete(@org.springframework.data.repository.query.Param("id") String id, @org.springframework.data.repository.query.Param("now") java.time.Instant now, @org.springframework.data.repository.query.Param("deadline") java.time.Instant deadline);
    @org.springframework.data.jpa.repository.Modifying(clearAutomatically = true, flushAutomatically = true)
    @org.springframework.data.jpa.repository.Query("update ServiceBooking b set b.status = 'CANCELLED', b.cancelledBy = 'SYSTEM', b.cancelledAt = :now, b.cancelReason = :reason where b.id = :id and b.status in ('REQUESTED','ACCEPTED')")
    int expire(@org.springframework.data.repository.query.Param("id") String id, @org.springframework.data.repository.query.Param("now") java.time.Instant now, @org.springframework.data.repository.query.Param("reason") String reason);
    @org.springframework.data.jpa.repository.Modifying(clearAutomatically = true, flushAutomatically = true)
    @org.springframework.data.jpa.repository.Query("update ServiceBooking b set b.status = :status, b.workAcceptedAt = :acceptedAt, b.autoAccepted = false, b.disputeReason = :reason, b.disputedAt = :disputedAt where b.id = :id and b.organizerId = :organizer and b.status = 'COMPLETED' and b.acceptanceDeadline >= :now")
    int respond(@org.springframework.data.repository.query.Param("id") String id, @org.springframework.data.repository.query.Param("organizer") String organizer, @org.springframework.data.repository.query.Param("now") java.time.Instant now, @org.springframework.data.repository.query.Param("status") String status, @org.springframework.data.repository.query.Param("acceptedAt") java.time.Instant acceptedAt, @org.springframework.data.repository.query.Param("reason") String reason, @org.springframework.data.repository.query.Param("disputedAt") java.time.Instant disputedAt);

    @org.springframework.data.jpa.repository.Modifying(clearAutomatically = true, flushAutomatically = true)
    @org.springframework.data.jpa.repository.Query("update ServiceBooking b set b.status = :status, b.workAcceptedAt = :acceptedAt, b.autoAccepted = false, b.disputeResolution = :outcome, b.disputeResolutionNote = :note, b.disputeResolvedBy = :actor, b.disputeResolvedAt = :now where b.id = :id and b.status = 'DISPUTED'")
    int resolveDispute(@org.springframework.data.repository.query.Param("id") String id, @org.springframework.data.repository.query.Param("status") String status, @org.springframework.data.repository.query.Param("acceptedAt") java.time.Instant acceptedAt, @org.springframework.data.repository.query.Param("outcome") String outcome, @org.springframework.data.repository.query.Param("note") String note, @org.springframework.data.repository.query.Param("actor") String actor, @org.springframework.data.repository.query.Param("now") java.time.Instant now);

    List<ServiceBooking> findByDisputeResolvedAtIsNotNullOrderByCreatedAtDesc();

    @org.springframework.data.jpa.repository.Modifying(clearAutomatically = true, flushAutomatically = true)
    @org.springframework.data.jpa.repository.Query("update ServiceBooking b set b.settledAt = :at, b.settlementOutcome = :outcome, b.amountFromTickets = :tickets, b.shortfallAmount = :shortfall where b.id = :id and b.settledAt is null")
    int recordSettlement(@org.springframework.data.repository.query.Param("id") String id, @org.springframework.data.repository.query.Param("outcome") String outcome, @org.springframework.data.repository.query.Param("tickets") Long tickets, @org.springframework.data.repository.query.Param("shortfall") Long shortfall, @org.springframework.data.repository.query.Param("at") java.time.Instant at);

    @org.springframework.data.jpa.repository.Modifying(clearAutomatically = true, flushAutomatically = true)
    @org.springframework.data.jpa.repository.Query("update ServiceBooking b set b.depositRefundedAt = :at where b.id = :id and b.depositRefundedAt is null")
    int recordRefund(@org.springframework.data.repository.query.Param("id") String id, @org.springframework.data.repository.query.Param("at") java.time.Instant at);

    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @org.springframework.data.jpa.repository.Query("select b from ServiceBooking b where b.id = :id")
    java.util.Optional<ServiceBooking> findForUpdate(@org.springframework.data.repository.query.Param("id") String id);

    List<ServiceBooking> findByOrganizerIdOrderByCreatedAtDesc(String organizerId);

    List<ServiceBooking> findByOrganizerIdAndEventIdOrderByCreatedAtDesc(String organizerId, String eventId);

    List<ServiceBooking> findByVendorIdOrderByCreatedAtDesc(String vendorId);

    List<ServiceBooking> findByEventIdOrderByCreatedAtDesc(String eventId);

    List<ServiceBooking> findByStatusOrderByCreatedAtDesc(String status);

    List<ServiceBooking> findAllByOrderByCreatedAtDesc();
}
