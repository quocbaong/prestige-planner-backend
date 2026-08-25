package com.prestigeplanner.order.service.impl;

import com.prestigeplanner.order.dto.response.OrderMetricsResponse;
import com.prestigeplanner.order.dto.response.OrderReportResponse;
import com.prestigeplanner.order.service.*;

import lombok.RequiredArgsConstructor;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
@ConditionalOnProperty(name = "prestigeplanner.order.persistence-enabled", havingValue = "true")
@RequiredArgsConstructor
public class OrderReportServiceImpl implements OrderReportService {
    private final OrderApplicationService application;

    @Override
    public OrderMetricsResponse metrics(UUID eventId, UUID organizerId) {
        return application.metrics(eventId, organizerId);
    }

    @Override
    public OrderReportResponse report(UUID eventId, UUID organizerId) {
        return application.report(eventId, organizerId);
    }
}
