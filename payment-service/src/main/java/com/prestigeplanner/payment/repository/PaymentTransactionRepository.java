package com.prestigeplanner.payment.repository;

import com.prestigeplanner.payment.dto.response.TransactionResponse;
import com.prestigeplanner.payment.entity.PaymentTransaction;
import com.prestigeplanner.payment.entity.PendingTransaction;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Repository
@ConditionalOnProperty(name = "prestigeplanner.payment.persistence-enabled", havingValue = "true")
public interface PaymentTransactionRepository extends JpaRepository<PaymentTransaction, UUID> {
    String PAYMENT_TYPES = "('TICKET_SALE', 'BOOKING_DEPOSIT', 'BOOKING_SHORTFALL')";

    @Query("select count(t) > 0 from PaymentTransaction t where t.registrationId = :registrationId "
            + "and t.status = 'SUCCESS' and t.type in " + PAYMENT_TYPES)
    boolean hasSuccessfulPayment(@Param("registrationId") UUID registrationId);
    java.util.Optional<PaymentTransaction> findByRegistrationId(UUID registrationId);
    @Modifying
    @Transactional
    @Query(value = """
            INSERT INTO transactions(id,user_id,organizer_id,event_id,registration_id,type,status,amount,description)
            VALUES (:id,:userId,:organizerId,:eventId,:registrationId,:type,'PENDING',:amount,:description)
            ON CONFLICT (registration_id) DO NOTHING
            """, nativeQuery = true)
    int savePending(@Param("id") UUID id, @Param("userId") UUID userId, @Param("organizerId") UUID organizerId,
                    @Param("eventId") UUID eventId, @Param("registrationId") UUID registrationId,
                    @Param("type") String type, @Param("amount") BigDecimal amount, @Param("description") String description);

    @Modifying
    @Transactional
    @Query(value = """
            INSERT INTO transactions(id,user_id,organizer_id,event_id,type,status,amount,description,reference)
            VALUES (:id,:userId,:organizerId,:eventId,'PLATFORM_FEE','SUCCESS',:amount,:description,:reference)
            ON CONFLICT (id) DO NOTHING
            """, nativeQuery = true)
    int insertPlatformFee(@Param("id") UUID id, @Param("userId") UUID userId,
                          @Param("organizerId") UUID organizerId, @Param("eventId") UUID eventId,
                          @Param("amount") BigDecimal amount, @Param("description") String description,
                          @Param("reference") String reference);

    /** registration_id stays null: the sale row already owns that unique column, so the reference carries it. */
    @Modifying
    @Transactional
    @Query(value = """
            INSERT INTO transactions(id,user_id,organizer_id,event_id,type,status,amount,description,reference)
            VALUES (:id,:userId,:organizerId,:eventId,'REFUND','SUCCESS',:amount,:description,:reference)
            ON CONFLICT (id) DO NOTHING
            """, nativeQuery = true)
    int insertRefund(@Param("id") UUID id, @Param("userId") UUID userId,
                     @Param("organizerId") UUID organizerId, @Param("eventId") UUID eventId,
                     @Param("amount") BigDecimal amount, @Param("description") String description,
                     @Param("reference") String reference);

    @Modifying
    @Query(value = """
            INSERT INTO transactions(id,user_id,organizer_id,withdrawal_id,type,status,amount,
                                     payment_method,description,reference,created_at,updated_at)
            VALUES (:withdrawalId,:organizerId,:organizerId,:withdrawalId,'WITHDRAWAL','SUCCESS',:amount,
                    'BANK_TRANSFER','Withdrawal to bank account',:reference,:paidAt,:paidAt)
            ON CONFLICT (withdrawal_id) WHERE withdrawal_id IS NOT NULL DO NOTHING
            """, nativeQuery = true)
    int insertWithdrawal(@Param("withdrawalId") UUID withdrawalId, @Param("organizerId") UUID organizerId,
                         @Param("amount") BigDecimal amount, @Param("reference") String reference,
                         @Param("paidAt") java.time.Instant paidAt);

    @Query("select new com.prestigeplanner.payment.entity.PendingTransaction(t.organizerId, t.amount) "
            + "from PaymentTransaction t where t.registrationId = :registrationId "
            + "and t.type in " + PAYMENT_TYPES + " and t.status = 'PENDING'")
    PendingTransaction findPending(@Param("registrationId") UUID registrationId);

    @Modifying
    @Transactional
    @Query("update PaymentTransaction t set t.status = 'SUCCESS', t.updatedAt = CURRENT_TIMESTAMP "
            + "where t.registrationId = :registrationId and t.type in " + PAYMENT_TYPES + " and t.status = 'PENDING'")
    int capture(@Param("registrationId") UUID registrationId);

    @Query("select coalesce(sum(t.amount), 0) from PaymentTransaction t "
            + "where t.organizerId = :organizerId and t.status = 'SUCCESS' and t.type = :type and not exists (select a.id from PaymentAuthorization a where a.purpose = 'SERVICE_BOOKING' and (a.registrationId = t.registrationId or cast(a.registrationId as string) = t.reference))")
    BigDecimal successfulAmount(@Param("organizerId") UUID organizerId, @Param("type") String type);

    @Query("select coalesce(sum(t.amount), 0) from PaymentTransaction t "
            + "where t.status = 'SUCCESS' and t.type = :type")
    BigDecimal successfulAmount(@Param("type") String type);

    @Query("select coalesce(sum(t.amount), 0) from PaymentTransaction t "
            + "where t.status = 'SUCCESS' and t.type = 'TICKET_SALE' "
            + "and not exists (select a.id from PaymentAuthorization a where a.purpose = 'SERVICE_BOOKING' "
            + "and (a.registrationId = t.registrationId or cast(a.registrationId as string) = t.reference))")
    BigDecimal successfulTicketSaleAmount();

    @Query("select coalesce(sum(t.amount), 0) from PaymentTransaction t "
            + "where t.status = 'SUCCESS' and (t.type = :type or (t.type = 'TICKET_SALE' "
            + "and exists (select a.id from PaymentAuthorization a where a.purpose = 'SERVICE_BOOKING' "
            + "and a.paymentKind = :kind and a.registrationId = t.registrationId)))")
    BigDecimal successfulBookingPaymentAmount(@Param("type") String type, @Param("kind") String kind);

    @Query("select new com.prestigeplanner.payment.dto.response.TransactionResponse("
            + "t.id,t.eventId,t.eventTitle,t.userName,t.userEmail,t.amount,t.fee,t.type,t.status,t.paymentMethod,t.description,t.createdAt) "
            + "from PaymentTransaction t where t.organizerId = :organizerId and t.status = 'SUCCESS' and not exists (select a.id from PaymentAuthorization a where a.purpose = 'SERVICE_BOOKING' and (a.registrationId = t.registrationId or cast(a.registrationId as string) = t.reference)) order by t.createdAt desc")
    List<TransactionResponse> findByOrganizer(@Param("organizerId") UUID organizerId);

    @Query("select new com.prestigeplanner.payment.dto.response.TransactionResponse("
            + "t.id,t.eventId,t.eventTitle,t.userName,t.userEmail,t.amount,t.fee,"
            + "case when t.type = 'TICKET_SALE' and a.purpose = 'SERVICE_BOOKING' and a.paymentKind = 'DEPOSIT' then 'BOOKING_DEPOSIT' "
            + "when t.type = 'TICKET_SALE' and a.purpose = 'SERVICE_BOOKING' and a.paymentKind = 'SHORTFALL' then 'BOOKING_SHORTFALL' "
            + "else t.type end,"
            + "t.status,t.paymentMethod,t.description,t.createdAt) "
            + "from PaymentTransaction t left join PaymentAuthorization a on a.registrationId = t.registrationId "
            + "order by t.createdAt desc")
    List<TransactionResponse> findAllResponses();

    @Query(value = "select date_trunc('day', created_at) as bucket, coalesce(sum(amount),0) as revenue, count(*) as count "
            + "from transactions where organizer_id=:organizerId and status='SUCCESS' and not exists (select 1 from payment_authorizations a where a.purpose='SERVICE_BOOKING' and (a.registration_id=transactions.registration_id or cast(a.registration_id as text)=transactions.reference)) "
            + "and (:ticketSalesOnly = false or type='TICKET_SALE') group by 1 order by 1", nativeQuery = true)
    List<Map<String, Object>> metricsByDay(@Param("organizerId") UUID organizerId, @Param("ticketSalesOnly") boolean ticketSalesOnly);

    @Query(value = "select date_trunc('month', created_at) as bucket, coalesce(sum(amount),0) as revenue, count(*) as count "
            + "from transactions where organizer_id=:organizerId and status='SUCCESS' and not exists (select 1 from payment_authorizations a where a.purpose='SERVICE_BOOKING' and (a.registration_id=transactions.registration_id or cast(a.registration_id as text)=transactions.reference)) "
            + "and (:ticketSalesOnly = false or type='TICKET_SALE') group by 1 order by 1", nativeQuery = true)
    List<Map<String, Object>> metricsByMonth(@Param("organizerId") UUID organizerId, @Param("ticketSalesOnly") boolean ticketSalesOnly);

    @Query(value = "select event_id as bucket, coalesce(sum(amount),0) as revenue, count(*) as count "
            + "from transactions where organizer_id=:organizerId and status='SUCCESS' and not exists (select 1 from payment_authorizations a where a.purpose='SERVICE_BOOKING' and (a.registration_id=transactions.registration_id or cast(a.registration_id as text)=transactions.reference)) "
            + "and (:ticketSalesOnly = false or type='TICKET_SALE') group by 1 order by 1", nativeQuery = true)
    List<Map<String, Object>> metricsByEvent(@Param("organizerId") UUID organizerId, @Param("ticketSalesOnly") boolean ticketSalesOnly);

    @Query(value = "select cast(date_trunc('day', created_at) as text) as \"groupKey\", "
            + "coalesce(max(event_title),cast(date_trunc('day', created_at) as text)) as \"groupLabel\", "
            + "coalesce(sum(amount),0) as revenue, count(*) as count from transactions "
            + "where organizer_id=:organizerId and status='SUCCESS' and not exists (select 1 from payment_authorizations a where a.purpose='SERVICE_BOOKING' and (a.registration_id=transactions.registration_id or cast(a.registration_id as text)=transactions.reference)) and type='TICKET_SALE' "
            + "group by 1 order by 1", nativeQuery = true)
    List<Map<String, Object>> ticketMetricsByDay(@Param("organizerId") UUID organizerId);

    @Query(value = "select cast(date_trunc('month', created_at) as text) as \"groupKey\", "
            + "coalesce(max(event_title),cast(date_trunc('month', created_at) as text)) as \"groupLabel\", "
            + "coalesce(sum(amount),0) as revenue, count(*) as count from transactions "
            + "where organizer_id=:organizerId and status='SUCCESS' and not exists (select 1 from payment_authorizations a where a.purpose='SERVICE_BOOKING' and (a.registration_id=transactions.registration_id or cast(a.registration_id as text)=transactions.reference)) and type='TICKET_SALE' "
            + "group by 1 order by 1", nativeQuery = true)
    List<Map<String, Object>> ticketMetricsByMonth(@Param("organizerId") UUID organizerId);

    @Query(value = "select cast(event_id as text) as \"groupKey\", coalesce(max(event_title),cast(event_id as text)) as \"groupLabel\", "
            + "coalesce(sum(amount),0) as revenue, count(*) as count from transactions "
            + "where organizer_id=:organizerId and status='SUCCESS' and not exists (select 1 from payment_authorizations a where a.purpose='SERVICE_BOOKING' and (a.registration_id=transactions.registration_id or cast(a.registration_id as text)=transactions.reference)) and type='TICKET_SALE' "
            + "group by 1 order by 1", nativeQuery = true)
    List<Map<String, Object>> ticketMetricsByEvent(@Param("organizerId") UUID organizerId);

    default List<Map<String, Object>> metrics(UUID organizerId, String groupBy, boolean ticketSalesOnly) {
        return switch (groupBy == null ? "month" : groupBy) {
            case "day" -> ticketSalesOnly ? ticketMetricsByDay(organizerId) : metricsByDay(organizerId, false);
            case "event" -> ticketSalesOnly ? ticketMetricsByEvent(organizerId) : metricsByEvent(organizerId, false);
            default -> ticketSalesOnly ? ticketMetricsByMonth(organizerId) : metricsByMonth(organizerId, false);
        };
    }
}
