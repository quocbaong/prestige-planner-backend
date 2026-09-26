package com.prestigeplanner.event.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "event_ticket_type_projection")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class EventTicketTypeProjection {
    @Id
    @Column(name = "id")
    private UUID id;

    @Column(name = "event_id")
    private UUID eventId;

    @Column(name = "name")
    private String name;

    @Column(name = "description")
    private String description;

    @Column(name = "price")
    private BigDecimal price;

    @Column(name = "total_quantity")
    private int totalQuantity;

    @Column(name = "sold_quantity")
    private int soldQuantity;

    @Column(name = "max_per_order")
    private int maxPerOrder;

    @Column(name = "sale_start_date")
    private Instant saleStartDate;

    @Column(name = "sale_end_date")
    private Instant saleEndDate;

    @Column(name = "is_active")
    private boolean active;

    @Column(name = "source_event_id")
    private UUID sourceEventId;

    @Column(name = "updated_at")
    private Instant updatedAt;
}
