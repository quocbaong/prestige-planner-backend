package com.prestigeplanner.order.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.UUID;

@Entity
@Table(name = "sample_order_side_effect")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SampleOrderSideEffect {
    @Id
    @Column(name = "source_event_id")
    private UUID sourceEventId;

    @Column(name = "order_id")
    private UUID orderId;

    @Column(name = "effect")
    private String effect;
}
