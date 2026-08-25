package com.prestigeplanner.event.controller;

import com.prestigeplanner.event.config.Identity;
import com.prestigeplanner.event.dto.request.ReviewRequest;
import com.prestigeplanner.event.dto.response.ReviewResponse;
import com.prestigeplanner.event.service.ReviewService;

import jakarta.validation.Valid;

import lombok.RequiredArgsConstructor;

import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.*;

@RestController
@RequiredArgsConstructor
public class ReviewController {
    private final ReviewService reviews;

    @GetMapping("/api/v1/attendee/reviews")
    List<ReviewResponse> mine(Authentication a) {
        return reviews.findByUser(Identity.user(a));
    }

    @PostMapping("/api/v1/attendee/reviews")
    ReviewResponse save(Authentication a, @Valid @RequestBody ReviewRequest r) {
        return reviews.save(Identity.user(a), r);
    }

    @GetMapping("/api/v1/attendee/reviews/events")
    List<ReviewResponse> event(@RequestParam UUID eventId) {
        return reviews.findByEvent(eventId);
    }
}
