package com.prestigeplanner.user.controller;

import com.prestigeplanner.user.dto.request.FeedbackActionRequest;
import com.prestigeplanner.user.dto.response.FeedbackPageResponse;
import com.prestigeplanner.user.service.FeedbackService;

import lombok.RequiredArgsConstructor;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class FeedbackController {
    private final FeedbackService feedback;

    @GetMapping("/api/v1/admin/feedback")
    public FeedbackPageResponse page() {
        return feedback.page();
    }

    @PostMapping("/api/v1/admin/feedback/action")
    public ResponseEntity<Void> action(@RequestBody FeedbackActionRequest request) {
        feedback.action(request);
        return ResponseEntity.ok().build();
    }
}
