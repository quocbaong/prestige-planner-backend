package com.prestigeplanner.ticket.entity;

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
@Table(name = "tickets")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class Ticket {
    @Id
    @Column(name = "id")
    private UUID id;

    @Column(name = "registration_id")
    private UUID registrationId;

    @Column(name = "event_id")
    private UUID eventId;

    @Column(name = "ticket_type_id")
    private UUID ticketTypeId;

    @Column(name = "ticket_code")
    private String ticketCode;

    @Column(name = "seat_key")
    private String seatKey;

    @Column(name = "seat_label")
    private String seatLabel;

    @Column(name = "status")
    private String status;

    @Column(name = "owner_id")
    private UUID ownerId;

    @Builder.Default
    @Column(name = "token_version", nullable = false)
    private int tokenVersion = 1;

    @Column(name = "transferred_at")
    private Instant transferredAt;

    @Column(name = "holder_name")
    private String holderName;

    @Column(name = "holder_email")
    private String holderEmail;

    @Column(name = "holder_phone")
    private String holderPhone;

    @Column(name = "checked_in_at")
    private Instant checkedInAt;

    @Column(name = "checked_in_by")
    private UUID checkedInBy;

    @Column(name = "created_at")
    private Instant createdAt;

    @Column(name = "updated_at")
    private Instant updatedAt;
}
