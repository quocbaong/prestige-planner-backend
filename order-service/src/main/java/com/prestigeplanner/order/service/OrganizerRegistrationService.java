package com.prestigeplanner.order.service;

import com.prestigeplanner.order.dto.response.RegistrationDetailResponse;
import com.prestigeplanner.order.dto.response.RegistrationResponse;

import java.util.List;
import java.util.UUID;

public interface OrganizerRegistrationService {
    List<RegistrationResponse> registrations(UUID eventId, UUID organizerId);

    RegistrationDetailResponse detail(UUID eventId, UUID registrationId, UUID organizerId);
}
