package com.prestigeplanner.order.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SampleOrderCreatedResponse {
    private UUID orderId;

    private UUID eventId;

    private String correlationId;

    private String traceId;
}
