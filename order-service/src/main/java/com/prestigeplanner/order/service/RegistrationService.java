package com.prestigeplanner.order.service;

import com.prestigeplanner.order.dto.request.RegisterEventRequest;
import com.prestigeplanner.order.dto.response.PaymentAuthorizationResponse;
import com.prestigeplanner.order.dto.response.RegistrationDetailResponse;

import java.util.List;
import java.util.UUID;

public interface RegistrationService {
    RegistrationDetailResponse register(
            UUID eventId, UUID attendeeId, String name, String email, RegisterEventRequest request);

    RegistrationDetailResponse register(
            UUID eventId,
            UUID attendeeId,
            String name,
            String email,
            String idempotencyKey,
            RegisterEventRequest request);

    RegistrationDetailResponse confirm(UUID eventId, UUID registrationId, UUID attendeeId);

    RegistrationDetailResponse cancel(UUID eventId, UUID registrationId, UUID attendeeId);

    List<RegistrationDetailResponse> mine(UUID attendeeId);

    RegistrationDetailResponse mineDetail(UUID registrationId, UUID attendeeId);

    /** The live payment link (or the reason there is no longer one) for a pending registration. */
    PaymentAuthorizationResponse paymentLink(UUID registrationId, UUID attendeeId);
}
