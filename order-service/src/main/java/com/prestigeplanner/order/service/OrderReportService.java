package com.prestigeplanner.order.service;

import com.prestigeplanner.order.dto.response.OrderMetricsResponse;
import com.prestigeplanner.order.dto.response.OrderReportResponse;

import java.util.UUID;

public interface OrderReportService {
    OrderMetricsResponse metrics(UUID eventId, UUID organizerId);

    OrderReportResponse report(UUID eventId, UUID organizerId);
}
