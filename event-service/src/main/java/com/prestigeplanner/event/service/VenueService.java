package com.prestigeplanner.event.service;

import com.prestigeplanner.event.dto.request.VenueRequest;
import com.prestigeplanner.event.dto.response.VenueResponse;

import java.util.*;

public interface VenueService {
    List<VenueResponse> findAll(UUID owner);

    VenueResponse create(UUID owner, VenueRequest r);

    VenueResponse update(UUID id, UUID owner, VenueRequest r);

    void delete(UUID id, UUID owner);
}
