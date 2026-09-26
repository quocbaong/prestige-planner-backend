package com.prestigeplanner.event.repository;

import com.prestigeplanner.event.entity.EventTicketTypeProjection;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

@Repository
public interface TicketProjectionRepository
        extends JpaRepository<EventTicketTypeProjection, UUID> {
    List<EventTicketTypeProjection> findByEventIdOrderByUpdatedAtAsc(UUID eventId);

    @Modifying
    @Transactional
    @Query(value = "delete from event_ticket_type_projection where event_id = :eventId", nativeQuery = true)
    int deleteByEventId(@Param("eventId") UUID eventId);

    @Modifying
    @Transactional
    @Query(value = "delete from event_ticket_type_projection where event_id = :eventId and id not in (:ids)", nativeQuery = true)
    int deleteByEventIdAndIdNotIn(@Param("eventId") UUID eventId, @Param("ids") List<UUID> ids);

    @Modifying
    @Transactional
    @Query(value = """
            insert into event_ticket_type_projection(
                id, event_id, name, description, price, total_quantity,
                sold_quantity, max_per_order, sale_start_date, sale_end_date,
                is_active, source_event_id, updated_at)
            values(:id, :eventId, :name, :description, :price, :totalQuantity,
                   :soldQuantity, :maxPerOrder,
                   cast(:saleStartDate as timestamptz), cast(:saleEndDate as timestamptz),
                   :active, :sourceEventId,
                   coalesce(cast(:updatedAt as timestamptz), now()))
            on conflict(id) do update set
                name = excluded.name,
                description = excluded.description,
                price = excluded.price,
                total_quantity = excluded.total_quantity,
                sold_quantity = excluded.sold_quantity,
                max_per_order = excluded.max_per_order,
                sale_start_date = excluded.sale_start_date,
                sale_end_date = excluded.sale_end_date,
                is_active = excluded.is_active,
                source_event_id = excluded.source_event_id,
                updated_at = excluded.updated_at
            """, nativeQuery = true)
    int upsert(
            @Param("id") UUID id,
            @Param("eventId") UUID eventId,
            @Param("name") String name,
            @Param("description") String description,
            @Param("price") java.math.BigDecimal price,
            @Param("totalQuantity") Integer totalQuantity,
            @Param("soldQuantity") Integer soldQuantity,
            @Param("maxPerOrder") Integer maxPerOrder,
            // The sale window is null for most ticket types, so these are cast explicitly:
            // Postgres cannot infer a bind type for a null parameter inside coalesce().
            @Param("saleStartDate") java.time.Instant saleStartDate,
            @Param("saleEndDate") java.time.Instant saleEndDate,
            @Param("active") Boolean active,
            @Param("sourceEventId") UUID sourceEventId,
            @Param("updatedAt") java.time.Instant updatedAt);
}
