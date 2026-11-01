package com.prestigeplanner.order.service.impl;

import com.prestigeplanner.order.dto.request.RegisterEventRequest;
import com.prestigeplanner.order.dto.response.PaymentAuthorizationResponse;
import com.prestigeplanner.order.dto.response.RegistrationDetailResponse;
import com.prestigeplanner.order.service.*;

import lombok.RequiredArgsConstructor;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;

@Service
@ConditionalOnProperty(name = "prestigeplanner.order.persistence-enabled", havingValue = "true")
@RequiredArgsConstructor
public class RegistrationServiceImpl implements RegistrationService {
    private final OrderApplicationService application;

    @Override
    public RegistrationDetailResponse register(
            UUID eventId,
            UUID attendeeId,
            String name,
            String email,
            RegisterEventRequest request) {
        return application.register(eventId, attendeeId, name, email, request);
    }

    @Override
    public RegistrationDetailResponse register(
            UUID eventId,
            UUID attendeeId,
            String name,
            String email,
            String idempotencyKey,
            RegisterEventRequest request) {
        return application.register(eventId, attendeeId, name, email, idempotencyKey, request);
    }

    @Override
    public RegistrationDetailResponse confirm(UUID eventId, UUID registrationId, UUID attendeeId) {
        return application.confirm(eventId, registrationId, attendeeId);
    }

    @Override
    public RegistrationDetailResponse cancel(UUID eventId, UUID registrationId, UUID attendeeId) {
        return application.cancel(eventId, registrationId, attendeeId);
    }

    @Override
    public List<RegistrationDetailResponse> mine(UUID attendeeId) {
        return application.mine(attendeeId);
    }

    @Override
    public RegistrationDetailResponse mineDetail(UUID registrationId, UUID attendeeId) {
        return application.mineDetail(registrationId, attendeeId);
    }

    @Override
    public PaymentAuthorizationResponse paymentLink(UUID registrationId, UUID attendeeId) {
        return application.paymentLink(registrationId, attendeeId);
    }
}
