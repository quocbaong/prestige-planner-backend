package com.prestigeplanner.order.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Entity
@Table(name = "registration_items")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RegistrationItem {
    @Id
    @Column(name = "id")
    private UUID id;

    @Column(name = "registration_id")
    private UUID registrationId;

    @Column(name = "ticket_type_id")
    private UUID ticketTypeId;

    @Column(name = "quantity")
    private int quantity;

    @Column(name = "unit_price")
    private BigDecimal unitPrice;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "seat_keys_json", columnDefinition = "jsonb")
    private List<String> seatKeysJson;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "seat_labels_json", columnDefinition = "jsonb")
    private Map<String, String> seatLabelsJson;

    @Column(name = "created_at")
    private Instant createdAt;
}
