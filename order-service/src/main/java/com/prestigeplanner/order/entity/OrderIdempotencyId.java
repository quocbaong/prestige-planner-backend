package com.prestigeplanner.order.entity;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.util.UUID;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class OrderIdempotencyId implements Serializable {
    private UUID attendeeId;
    private String idempotencyKey;
}
