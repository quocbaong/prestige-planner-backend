package com.prestigeplanner.event.client;

import com.fasterxml.jackson.annotation.JsonAlias;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TicketCatalogSnapshot {
    private UUID id;
    private String name;
    private String description;
    private BigDecimal price;
    private Integer totalQuantity;
    private Integer soldQuantity;
    private Integer maxPerOrder;
    private Instant saleStartDate;
    private Instant saleEndDate;
    /**
     * ticket-service publishes this field as {@code isActive} (Lombok generates
     * {@code getIsActive()} for its {@code Boolean isActive}, so Jackson's bean naming
     * emits {@code isActive}). The alias keeps the two services bound together; without
     * it Jackson silently drops the value and the projection defaults to active.
     */
    @JsonAlias("isActive")
    private Boolean active;
    private Instant updatedAt;
}
