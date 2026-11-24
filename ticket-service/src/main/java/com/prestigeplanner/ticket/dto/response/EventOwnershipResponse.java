package com.prestigeplanner.ticket.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class EventOwnershipResponse {
    private UUID eventId;
    private String title;

    private UUID organizerId;

    /**
     * The event's lifecycle state as its enum label ({@code DRAFT}, {@code PUBLISHED},
     * {@code CANCELLED}). event-service has always sent it; this end simply never read it, so
     * Jackson dropped it. The delete guard is the first caller that needs it.
     */
    private String status;
    private java.time.Instant startDate;
    private java.time.Instant endDate;
    @com.fasterxml.jackson.annotation.JsonProperty("isOnline")
    private Boolean isOnline;
}
