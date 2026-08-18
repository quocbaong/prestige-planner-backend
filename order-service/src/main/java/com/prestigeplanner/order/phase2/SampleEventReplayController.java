package com.prestigeplanner.order.phase2;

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
public class SampleEventReplayController {
    private final OutboxPublisher publisher;

    public SampleEventReplayController(OutboxPublisher publisher) {
        this.publisher = publisher;
    }

    @PostMapping("/{eventId}/replay")
    public ResponseEntity<Void> replay(@PathVariable UUID eventId) {
        publisher.replay(eventId);
        return ResponseEntity.accepted().build();
    }
}
