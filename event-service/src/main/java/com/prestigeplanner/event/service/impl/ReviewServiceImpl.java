package com.prestigeplanner.event.service.impl;

import com.prestigeplanner.event.dto.request.ReviewRequest;
import com.prestigeplanner.event.dto.response.ReviewResponse;
import com.prestigeplanner.event.service.*;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;

import java.util.*;

@Service
@RequiredArgsConstructor
public class ReviewServiceImpl implements ReviewService {
    private final EventApplicationService events;

    @Override
    public List<ReviewResponse> findByUser(UUID user) {
        return events.reviews(user);
    }

    @Override
    public ReviewResponse save(UUID user, ReviewRequest r) {
        return events.review(user, r);
    }

    @Override
    public List<ReviewResponse> findByEvent(UUID eventId) {
        return events.eventReviews(eventId);
    }
}
