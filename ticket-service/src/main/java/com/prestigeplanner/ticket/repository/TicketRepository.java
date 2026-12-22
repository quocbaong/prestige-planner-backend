package com.prestigeplanner.ticket.repository;

import com.prestigeplanner.ticket.entity.Ticket;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface TicketRepository extends JpaRepository<Ticket, UUID>, TicketRepositoryCustom {
    Optional<Ticket> findByTicketCode(String ticketCode);

    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from Ticket t where t.ticketCode = :code")
    Optional<Ticket> findByTicketCodeForUpdate(@Param("code") String code);

    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from Ticket t where t.id = :id")
    Optional<Ticket> findByIdForUpdate(@Param("id") UUID id);

    List<Ticket> findByRegistrationIdOrderByTicketTypeIdAscCreatedAtAsc(UUID registrationId);

    long countByTicketTypeId(UUID ticketTypeId);

    // Only a PENDING ticket can be prepared. A released (CANCELLED) ticket has lost its QR on purpose;
    // preparing it again would take a seat that no live ticket owns and nothing would ever give back.
    @Query(value = """
            select t.id as "ticketId", t.event_id as "eventId", t.ticket_code as "ticketCode"
              from tickets t
             where t.registration_id = :registrationId
               and t.status = 'PENDING'
               and not exists (select 1 from qr_codes q where q.ticket_id = t.id)
             order by t.ticket_type_id, t.created_at
            """, nativeQuery = true)
    List<PendingQrTicketProjection> findPendingQr(@Param("registrationId") UUID registrationId);

    @Query(value = """
            select t.*
              from tickets t
             where t.registration_id = :registrationId
               and t.status = 'PENDING'
               and not exists (select 1 from qr_codes q where q.ticket_id = t.id)
             order by t.ticket_type_id, t.created_at
             for update
            """, nativeQuery = true)
    List<Ticket> findPendingQrForUpdate(@Param("registrationId") UUID registrationId);

    @Query(value = """
            select t.*
              from tickets t
             where t.registration_id = :registrationId
               and t.status in ('PENDING', 'ACTIVE')
             order by t.ticket_type_id, t.created_at
             for update
            """, nativeQuery = true)
    List<Ticket> findReleasableForUpdate(@Param("registrationId") UUID registrationId);

    @Query(value = """
            select t.id as "id", t.event_id as "eventId", t.ticket_code as "ticketCode",
                   tt.name as "ticketTypeName", tt.price as "ticketPrice", t.status as "status",
                   q.token as "qrToken", q.image_url as "qrImageUrl", t.checked_in_at as "checkedInAt",
                   t.holder_name as "holderName", t.holder_email as "holderEmail",
                   t.seat_key as "seatKey", t.seat_label as "seatLabel"
              from tickets t
              join ticket_types tt on tt.id = t.ticket_type_id
              left join qr_codes q on q.ticket_id = t.id
             where t.registration_id = :registrationId
             order by t.ticket_type_id, t.created_at
            """, nativeQuery = true)
    List<TicketRowProjection> findRowsByRegistrationId(@Param("registrationId") UUID registrationId);

    @Query(value = """
            select t.id as "id", t.event_id as "eventId", t.registration_id as "registrationId", t.ticket_code as "ticketCode",
                   tt.name as "ticketTypeName", tt.price as "ticketPrice", t.status as "status",
                   q.token as "qrToken", q.image_url as "qrImageUrl", t.checked_in_at as "checkedInAt",
                   t.holder_name as "holderName", t.holder_email as "holderEmail",
                   t.seat_key as "seatKey", t.seat_label as "seatLabel"
              from tickets t
              join ticket_types tt on tt.id = t.ticket_type_id
              left join qr_codes q on q.ticket_id = t.id
             where t.event_id = :eventId
             order by t.created_at, t.id
            """, nativeQuery = true)
    List<TicketReportRowProjection> findRowsByEventId(@Param("eventId") UUID eventId);

    @Query(value = """
            select t.id as "id", t.event_id as "eventId", t.ticket_code as "ticketCode",
                   tt.name as "ticketTypeName", tt.price as "ticketPrice", t.status as "status",
                   q.token as "qrToken", q.image_url as "qrImageUrl", t.checked_in_at as "checkedInAt",
                   t.holder_name as "holderName", t.holder_email as "holderEmail",
                   t.seat_key as "seatKey", t.seat_label as "seatLabel"
              from tickets t
              join ticket_types tt on tt.id = t.ticket_type_id
              left join qr_codes q on q.ticket_id = t.id
             where t.id = :ticketId
            """, nativeQuery = true)
    Optional<TicketRowProjection> findRowById(@Param("ticketId") UUID ticketId);

    @Query(value = """
            select t.*
              from tickets t
             where t.event_id = :eventId
               and t.seat_key in (:seatKeys)
               and t.status in ('PENDING', 'ACTIVE', 'USED')
            """, nativeQuery = true)
    List<Ticket> findConflictingSeats(
            @Param("eventId") UUID eventId,
            @Param("seatKeys") java.util.Collection<String> seatKeys);

    @Query(value = """
            select t.seat_key as "seatKey", t.status as "status"
              from tickets t
             where t.event_id = :eventId
               and t.seat_key is not null
               and t.status in ('PENDING', 'ACTIVE', 'USED')
            """, nativeQuery = true)
    List<Object[]> findTakenSeatStatuses(@Param("eventId") UUID eventId);

    @Modifying
    @Transactional
    @Query(value = """
            update tickets
               set status = 'USED', checked_in_at = now(), checked_in_by = :checkedInBy,
                   updated_at = now()
             where id = :ticketId and event_id = :eventId and status = 'ACTIVE'
            """, nativeQuery = true)
    int markUsed(
            @Param("ticketId") UUID ticketId,
            @Param("eventId") UUID eventId,
            @Param("checkedInBy") UUID checkedInBy);

    @Query(value = "select count(*) from tickets where registration_id = :registrationId and not exists (select 1 from qr_codes where qr_codes.ticket_id = tickets.id)", nativeQuery = true)
    long countPendingQr(@Param("registrationId") UUID registrationId);

    @Query(value = """
            select t.*
              from tickets t
             where t.event_id = :eventId
               and lower(t.holder_email) = lower(:email)
               and t.status in ('ACTIVE', 'USED')
             order by t.created_at asc
             limit 1
            """, nativeQuery = true)
    Optional<Ticket> findValidTicketForLiveEvent(
            @Param("eventId") UUID eventId,
            @Param("email") String email);

    @Query(value = """
            select
              count(*) filter (where t.status = 'ACTIVE' and q.ticket_id is not null) as "active",
              count(*) filter (where t.status = 'USED') as "checked",
              count(*) filter (where t.status = 'CANCELLED') as "cancelled",
              coalesce((select sum(tt.total_quantity) from ticket_types tt where tt.event_id = :eventId), 0) as "totalCapacity",
              coalesce((select sum(tt.sold_quantity) from ticket_types tt where tt.event_id = :eventId), 0) as "typeSold",
              (select count(*) from ticket_types tt where tt.event_id = :eventId) as "ticketTypeCount",
              count(q.ticket_id) as "qrIssued"
            from tickets t
            left join qr_codes q on q.ticket_id = t.id
           where t.event_id = :eventId
            """, nativeQuery = true)
    TicketMetricProjection metricsProjection(@Param("eventId") UUID eventId);
}
