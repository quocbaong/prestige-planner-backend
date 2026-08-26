package com.prestigeplanner.event.repository;

import com.prestigeplanner.event.entity.Invitation;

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
public interface InvitationRepository extends JpaRepository<Invitation, UUID> {
    List<Invitation> findByEventIdOrderByCreatedAtDesc(UUID eventId);
    Optional<Invitation> findByIdAndEventId(UUID id, UUID eventId);
    Optional<Invitation> findByToken(String token);

    @Query(value = "select count(*) from invitations where event_id = :eventId and status = 'ACCEPTED'::invite_status", nativeQuery = true)
    int countAcceptedByEventId(@Param("eventId") UUID eventId);

    @Modifying
    @Transactional
    @Query(value = "insert into invitations(id,event_id,invited_by,email,token) values(:id,:eventId,:owner,:email,:token)", nativeQuery = true)
    int insertInvitation(
            @Param("id") UUID id,
            @Param("eventId") UUID eventId,
            @Param("owner") UUID owner,
            @Param("email") String email,
            @Param("token") String token);

    @Modifying
    @Transactional
    @Query(value = "update invitations set status = 'ACCEPTED'::invite_status, responded_at = now(), updated_at = now() where id = :id", nativeQuery = true)
    int accept(@Param("id") UUID id);
}
