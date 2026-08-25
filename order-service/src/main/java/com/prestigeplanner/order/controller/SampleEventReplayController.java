package com.prestigeplanner.order.controller;

import com.prestigeplanner.order.dto.request.*;
import com.prestigeplanner.order.dto.response.*;
import com.prestigeplanner.order.outbox.OutboxPublisher;

import lombok.RequiredArgsConstructor;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/internal/phase2/sample-events")
@ConditionalOnProperty(name = "prestigeplanner.sample-flow.enabled", havingValue = "true")
@RequiredArgsConstructor
public class SampleEventReplayController {
    private final OutboxPublisher publisher;

    @PostMapping("/{eventId}/replay")
    public ResponseEntity<Void> replay(@PathVariable UUID eventId) {
        publisher.replay(eventId);
        return ResponseEntity.accepted().build();
    }
}
