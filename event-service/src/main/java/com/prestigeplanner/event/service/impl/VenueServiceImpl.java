package com.prestigeplanner.event.service.impl;

import com.prestigeplanner.event.dto.request.VenueRequest;
import com.prestigeplanner.event.dto.response.VenueResponse;
import com.prestigeplanner.event.service.*;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;

import java.util.*;

@Service
@RequiredArgsConstructor
public class VenueServiceImpl implements VenueService {
    private final EventApplicationService events;

    @Override
    public List<VenueResponse> findAll(UUID owner) {
        return events.venues(owner);
    }

    @Override
    public VenueResponse create(UUID owner, VenueRequest r) {
        return events.createVenue(owner, r);
    }

    @Override
    public VenueResponse update(UUID id, UUID owner, VenueRequest r) {
        return events.updateVenue(id, owner, r);
    }

    @Override
    public void delete(UUID id, UUID owner) {
        events.deleteVenue(id, owner);
    }
}
