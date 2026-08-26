package com.prestigeplanner.ticket.repository;

import com.prestigeplanner.ticket.entity.TicketIssuance;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;
import java.util.Optional;

@Repository
public interface TicketIssuanceRepository extends JpaRepository<TicketIssuance, UUID> {
    Optional<TicketIssuance> findByRegistrationId(UUID registrationId);

    @Modifying
    @Transactional
    @Query(value = """
            insert into ticket_issuance(registration_id,event_id,request_hash)
            values(:registrationId,:eventId,:requestHash)
            on conflict(registration_id) do nothing
            """, nativeQuery = true)
    int insertIfAbsent(
            @Param("registrationId") UUID registrationId,
            @Param("eventId") UUID eventId,
            @Param("requestHash") String requestHash);

    @Modifying
    @Transactional
    @Query(value = "update ticket_issuance set request_hash = :requestHash, event_id = :eventId where registration_id = :registrationId", nativeQuery = true)
    int rewriteHash(
            @Param("registrationId") UUID registrationId,
            @Param("eventId") UUID eventId,
            @Param("requestHash") String requestHash);
}
