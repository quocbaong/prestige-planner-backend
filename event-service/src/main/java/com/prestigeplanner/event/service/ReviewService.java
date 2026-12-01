package com.prestigeplanner.event.service;

import com.prestigeplanner.event.dto.request.ReviewRequest;
import com.prestigeplanner.event.dto.response.ReviewResponse;

import java.util.*;

public interface ReviewService {
    List<ReviewResponse> findByUser(UUID user);

    ReviewResponse save(UUID user, ReviewRequest r);

    List<ReviewResponse> findByEvent(UUID eventId);

    List<Map<String, Object>> summarizeOrganizerRatings();

    List<Map<String, Object>> summarizeEventRatings();
}
