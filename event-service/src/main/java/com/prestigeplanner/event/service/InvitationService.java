package com.prestigeplanner.event.service;

import com.prestigeplanner.event.dto.request.InvitationRequest;
import com.prestigeplanner.event.dto.response.InvitationResponse;

import java.util.*;

public interface InvitationService {
    List<InvitationResponse> findByEvent(UUID eventId, UUID owner);

    List<InvitationResponse> create(UUID eventId, UUID owner, InvitationRequest r);

    InvitationResponse accept(String token);

    InvitationResponse getByToken(String token);
}
