package com.prestigeplanner.ticket.repository;

import com.prestigeplanner.ticket.entity.QrCode;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Repository
public interface QrCodeRepository extends JpaRepository<QrCode, UUID> {
    boolean existsByTicketId(UUID ticketId);

    @Modifying
    @Transactional
    @Query("delete from QrCode q where q.ticketId = :ticketId")
    int deleteByTicketId(@Param("ticketId") UUID ticketId);

    @Modifying
    @Transactional
    @Query(value = """
            insert into qr_codes(id,ticket_id,token,image_url,created_at,updated_at)
            values(:id,:ticketId,:token,:imageUrl,now(),now())
            on conflict(ticket_id) do nothing
            """, nativeQuery = true)
    int insertIfAbsent(
            @Param("id") UUID id,
            @Param("ticketId") UUID ticketId,
            @Param("token") String token,
            @Param("imageUrl") String imageUrl);
}
