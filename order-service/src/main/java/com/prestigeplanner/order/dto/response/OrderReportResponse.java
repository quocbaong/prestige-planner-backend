package com.prestigeplanner.order.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;
import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class OrderReportResponse {
    private UUID eventId;

    private String owner;

    private OrderMetricsResponse metrics;

    private List<OrderRegistrationReportRowResponse> registrations;

    private List<OrderItemReportRowResponse> itemBreakdown;
}
