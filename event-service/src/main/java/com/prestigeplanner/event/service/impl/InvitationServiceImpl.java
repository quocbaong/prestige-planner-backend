package com.prestigeplanner.event.service.impl;

import com.prestigeplanner.event.dto.request.InvitationRequest;
import com.prestigeplanner.event.dto.response.InvitationResponse;
import com.prestigeplanner.event.service.*;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;

import java.util.*;

@Service
@RequiredArgsConstructor
public class InvitationServiceImpl implements InvitationService {
    private final EventApplicationService events;

    @Override
    public List<InvitationResponse> findByEvent(UUID eventId, UUID owner) {
        return events.invitations(eventId, owner);
    }

    @Override
    public List<InvitationResponse> create(UUID eventId, UUID owner, InvitationRequest r) {
        return events.createInvitations(eventId, owner, r);
    }

    @Override
    public InvitationResponse accept(String token) {
        return events.accept(token);
    }
}
