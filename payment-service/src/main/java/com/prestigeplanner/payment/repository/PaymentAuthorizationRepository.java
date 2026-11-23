package com.prestigeplanner.payment.repository;

import com.prestigeplanner.payment.entity.PaymentAuthorization;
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
public interface PaymentAuthorizationRepository extends JpaRepository<PaymentAuthorization, UUID> {
    /**
     * The gateway's id for the payment travels with the row because the webhook can only carry that: it
     * has no registration id to send back. It is written by both branches -- a retried authorisation must
     * leave the row pointing at the link that is actually live.
     */
    @Modifying
    @Transactional
    @Query(value = """
            INSERT INTO payment_authorizations(id,registration_id,user_id,event_id,amount,provider,status,payment_url,message,provider_order_code)
            VALUES (:id,:registrationId,:userId,:eventId,:amount,:provider,:status,:paymentUrl,:message,:providerOrderCode)
            ON CONFLICT (registration_id) DO UPDATE SET provider=excluded.provider,status=excluded.status,
            payment_url=excluded.payment_url,message=excluded.message,
            provider_order_code=excluded.provider_order_code,
            qr_code=NULL,account_number=NULL,account_name=NULL,bank_bin=NULL,
            payment_description=NULL,payment_expires_at=NULL,updated_at=now(),
            reconciliation_attempts=0,next_reconciliation_at=NULL,reconciled_at=NULL
            WHERE payment_authorizations.status IN ('PENDING','CANCELLED','EXPIRED','FAILED')
            """, nativeQuery = true)
    int upsert(@Param("id") UUID id, @Param("registrationId") UUID registrationId,
               @Param("userId") UUID userId, @Param("eventId") UUID eventId,
               @Param("amount") BigDecimal amount, @Param("provider") String provider,
               @Param("status") String status, @Param("paymentUrl") String paymentUrl,
               @Param("message") String message, @Param("providerOrderCode") String providerOrderCode);

    /**
     * Stores the transfer instructions returned by the gateway after the link is created. Kept separate
     * from {@link #upsert} so callers that only know the link identity cannot accidentally overwrite the
     * bank/QR block, and so a webhook that settles first keeps its verdict.
     */
    @Modifying
    @Transactional
    @Query(value = """
            UPDATE payment_authorizations
               SET qr_code=:qrCode,account_number=:accountNumber,account_name=:accountName,
                   bank_bin=:bankBin,payment_description=:paymentDescription,
                   payment_expires_at=:paymentExpiresAt,updated_at=now()
             WHERE registration_id=:registrationId AND status='PENDING'
            """, nativeQuery = true)
    int updateLinkInstructions(@Param("registrationId") UUID registrationId,
                               @Param("qrCode") String qrCode,
                               @Param("accountNumber") String accountNumber,
                               @Param("accountName") String accountName,
                               @Param("bankBin") String bankBin,
                               @Param("paymentDescription") String paymentDescription,
                               @Param("paymentExpiresAt") Instant paymentExpiresAt);

    /**
     * The one mapping a webhook needs. Scoped by provider as well as order code: two gateways are free to
     * mint the same number, and paying the right amount against the wrong gateway is still a wrong trade.
     */
    @Query(value = "SELECT * FROM payment_authorizations "
            + "WHERE provider=:provider AND provider_order_code=:providerOrderCode", nativeQuery = true)
    Optional<PaymentAuthorization> findByProviderOrderCode(@Param("provider") String provider,
                                                           @Param("providerOrderCode") String providerOrderCode);

    @Modifying
    @Transactional
    @Query(value = "UPDATE payment_authorizations SET purpose=:purpose,payee_type=:payeeType,"
            + "vendor_id=:vendorId,booking_id=:bookingId,payment_kind=:paymentKind WHERE registration_id=:registrationId",
            nativeQuery = true)
    int updatePaymentContext(@Param("registrationId") UUID registrationId, @Param("purpose") String purpose,
                             @Param("payeeType") String payeeType, @Param("vendorId") UUID vendorId,
                             @Param("bookingId") String bookingId, @Param("paymentKind") String paymentKind);

    boolean existsByProviderAndProviderOrderCodeAndRegistrationIdNot(String provider, String providerOrderCode,
                                                                     UUID registrationId);

    /**
     * Serialises two registrations that happen to derive the same gateway order code. The lock is held
     * until the current transaction ends, so the second caller can see the first caller's row and move
     * to the next deterministic code instead of racing the unique index.
     */
    @Query(value = "SELECT pg_advisory_xact_lock(hashtext(:key))", nativeQuery = true)
    void lockOrderCode(@Param("key") String key);

    /** One row per registration (the upsert conflicts on it), which is how the sandbox page finds its payment. */
    Optional<PaymentAuthorization> findByRegistrationId(UUID registrationId);

    /**
     * The same row, held for the rest of the caller's transaction.
     *
     * <p>A retry that finds a dead link has to replace it under a new order code. Two concurrent retries
     * must agree on one replacement; without this lock both would read the same dead code, derive the same
     * replacement code and race the gateway, turning a retry into a duplicate-order 500.
     */
    @Query(value = "SELECT * FROM payment_authorizations WHERE registration_id=:registrationId FOR UPDATE",
            nativeQuery = true)
    Optional<PaymentAuthorization> findByRegistrationIdForUpdate(@Param("registrationId") UUID registrationId);

    /**
     * Writes a status and, when it is a terminal link state, schedules the first post-terminal check.
     *
     * <p>A terminal status is a local conclusion, not a statement that the gateway never took money:
     * the payer can complete a transfer while cancellation is in flight. Scheduling the check in the
     * same statement means a row cannot become terminal without entering the safety net.
     */
    @Modifying
    @Transactional
    @Query(value = "UPDATE payment_authorizations SET status=:status,updated_at=now(),"
            + "next_reconciliation_at=CASE "
            + "  WHEN :status IN ('CANCELLED','EXPIRED','FAILED') AND reconciled_at IS NULL "
            + "       THEN now() + interval '5 minutes' "
            + "  WHEN :status = 'PENDING' THEN NULL "
            + "  ELSE next_reconciliation_at END,"
            + "reconciled_at=CASE WHEN :status = 'PENDING' THEN NULL ELSE reconciled_at END,"
            + "reconciliation_attempts=CASE WHEN :status = 'PENDING' THEN 0 "
            + "  ELSE reconciliation_attempts END "
            + "WHERE registration_id=:registrationId", nativeQuery = true)
    int markStatus(@Param("registrationId") UUID registrationId, @Param("status") String status);

    /**
     * Writes a terminal conclusion only while the row is still waiting.
     *
     * <p>A mismatch is a reason to stop asking, not a verdict that may overwrite one already reached: a
     * late, bogus delivery for a booking that has since settled must not turn SUCCEEDED back into
     * AMOUNT_MISMATCH. The {@code status='PENDING'} predicate is what makes that impossible.
     *
     * <p>The conditional update also schedules the post-terminal check for the same reason as
     * {@link #markStatus(UUID, String)}: cancellation succeeds locally before the gateway's view is
     * necessarily complete.
     */
    @Modifying
    @Transactional
    @Query(value = "UPDATE payment_authorizations SET status=:status,updated_at=now(),"
            + "next_reconciliation_at=CASE "
            + "  WHEN :status IN ('CANCELLED','EXPIRED','FAILED') AND reconciled_at IS NULL "
            + "       THEN now() + interval '5 minutes' "
            + "  ELSE next_reconciliation_at END,"
            + "reconciliation_attempts=CASE WHEN :status IN ('CANCELLED','EXPIRED','FAILED') THEN 0 "
            + "  ELSE reconciliation_attempts END "
            + "WHERE registration_id=:registrationId AND status='PENDING'", nativeQuery = true)
    int markStatusIfPending(@Param("registrationId") UUID registrationId, @Param("status") String status);

    /**
     * Writes a gateway conclusion that is allowed to replace a terminal link status, but never a
     * settled one. Used when a cancelled row turns out to have money with the wrong amount, or money
     * that cannot be posted because the transaction row is missing.
     */
    @Modifying
    @Transactional
    @Query(value = "UPDATE payment_authorizations SET status=:status,updated_at=now(),"
            + "next_reconciliation_at=NULL "
            + "WHERE registration_id=:registrationId AND status <> 'SUCCEEDED'", nativeQuery = true)
    int markStatusIfNotSucceeded(@Param("registrationId") UUID registrationId, @Param("status") String status);

    /** Records that the gateway gave a definitive answer, so the safety net can stop asking. */
    @Modifying
    @Transactional
    @Query(value = "UPDATE payment_authorizations SET reconciled_at=now(),next_reconciliation_at=NULL,"
            + "reconciliation_attempts=reconciliation_attempts+1 "
            + "WHERE registration_id=:registrationId AND reconciled_at IS NULL", nativeQuery = true)
    int markTerminalReconciled(@Param("registrationId") UUID registrationId);

    /** Keeps an unresolved terminal row in the queue without retrying it on every scheduler tick. */
    @Modifying
    @Transactional
    @Query(value = "UPDATE payment_authorizations SET next_reconciliation_at=:nextCheckAt,"
            + "reconciliation_attempts=reconciliation_attempts+1 "
            + "WHERE registration_id=:registrationId AND reconciled_at IS NULL", nativeQuery = true)
    int rescheduleTerminalReconciliation(@Param("registrationId") UUID registrationId,
                                         @Param("nextCheckAt") Instant nextCheckAt);

    /**
     * Authorisations the webhook never settled, oldest first, so the reconciliation job can ask the gateway
     * itself what happened to them. Only rows that have a gateway reference can be asked about at all.
     *
     * <p>Bounded by {@code limit} on purpose: every row costs one outbound HTTP call, and a backlog must be
     * worked down over several passes rather than in one burst that starves the request threads.
     */
    @Query(value = "SELECT * FROM payment_authorizations WHERE status='PENDING' "
            + "AND provider_order_code IS NOT NULL AND updated_at < :cutoff "
            + "ORDER BY updated_at LIMIT :limit", nativeQuery = true)
    List<PaymentAuthorization> findUnsettledPending(@Param("cutoff") Instant cutoff, @Param("limit") int limit);

    /**
     * Terminal rows whose local conclusion may have outrun the gateway's: the payment link was
     * cancelled or expired, but a transfer could already have been captured. They stay here until
     * {@code reconciled_at} says the gateway gave a definitive answer; there is deliberately no age
     * cutoff, because a refund obligation does not expire.
     *
     * <p>The cutoff keeps a just-written terminal row out of the first pass: the gateway and the
     * webhook deserve a short grace period before the safety net asks again.
     */
    @Query(value = "SELECT * FROM payment_authorizations "
            + "WHERE status IN ('CANCELLED','EXPIRED','FAILED') "
            + "AND provider_order_code IS NOT NULL AND reconciled_at IS NULL "
            + "AND updated_at < :cutoff "
            + "AND (next_reconciliation_at IS NULL OR next_reconciliation_at <= :now) "
            + "ORDER BY COALESCE(next_reconciliation_at, updated_at), updated_at "
            + "LIMIT :limit", nativeQuery = true)
    List<PaymentAuthorization> findTerminalDueForRecheck(@Param("now") Instant now,
                                                         @Param("cutoff") Instant cutoff,
                                                         @Param("limit") int limit);

    /**
     * The daily settlement audit's queue: every recent authorisation that is not already settled,
     * including terminal rows that the normal pass already checked. This is the independent pass that
     * catches a scheduler outage, a missed backoff, or a gateway that was late to expose the payment.
     */
    @Query(value = "SELECT * FROM payment_authorizations "
            + "WHERE provider_order_code IS NOT NULL AND status <> 'SUCCEEDED' "
            + "AND updated_at >= :since AND id > :afterId "
            + "ORDER BY id LIMIT :limit", nativeQuery = true)
    List<PaymentAuthorization> findRecentUnsettledForAudit(@Param("since") Instant since,
                                                           @Param("afterId") UUID afterId,
                                                           @Param("limit") int limit);
}
