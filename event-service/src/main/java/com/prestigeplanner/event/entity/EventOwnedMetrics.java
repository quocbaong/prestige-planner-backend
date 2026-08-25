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

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "event_owned_metrics")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class EventOwnedMetrics {
    @Id
    @Column(name = "event_id")
    private UUID eventId;

    @Column(name = "page_views")
    private long pageViews;

    @Column(name = "ticket_clicks")
    private long ticketClicks;

    @Column(name = "checkout_count")
    private long checkoutCount;

    @Column(name = "completed_count")
    private long completedCount;

    @Column(name = "checked_in_count")
    private long checkedInCount;

    @Column(name = "updated_at")
    private Instant updatedAt;
}
