package com.prestigeplanner.order.service.impl;

import com.prestigeplanner.order.dto.response.RegistrationDetailResponse;
import com.prestigeplanner.order.dto.response.RegistrationResponse;
import com.prestigeplanner.order.service.*;

import lombok.RequiredArgsConstructor;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;

@Service
@ConditionalOnProperty(name = "prestigeplanner.order.persistence-enabled", havingValue = "true")
@RequiredArgsConstructor
public class OrganizerRegistrationServiceImpl implements OrganizerRegistrationService {
    private final OrderApplicationService application;

    @Override
    public List<RegistrationResponse> registrations(UUID eventId, UUID organizerId) {
        return application.eventRegistrations(eventId, organizerId);
    }

    @Override
    public RegistrationDetailResponse detail(UUID eventId, UUID registrationId, UUID organizerId) {
        return application.eventDetail(eventId, registrationId, organizerId);
    }
}
