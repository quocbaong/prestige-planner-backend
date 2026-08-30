package com.prestigeplanner.order.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "order_idempotency")
@IdClass(OrderIdempotencyId.class)
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class OrderIdempotency {
    @Id
    @Column(name = "attendee_id")
    private UUID attendeeId;

    @Column(name = "idempotency_key")
    @Id
    private String idempotencyKey;

    @Column(name = "request_hash")
    private String requestHash;

    @Column(name = "registration_id")
    private UUID registrationId;

    @Column(name = "status")
    private String status;

    @Column(name = "created_at")
    private Instant createdAt;

    @Column(name = "updated_at")
    private Instant updatedAt;
}
