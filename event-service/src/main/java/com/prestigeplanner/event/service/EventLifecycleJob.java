package com.prestigeplanner.event.service;

import com.prestigeplanner.event.repository.EventRepository;

import lombok.RequiredArgsConstructor;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

@Component
@RequiredArgsConstructor
public class EventLifecycleJob {
    private final EventRepository events;

    @Scheduled(
            fixedDelayString = "${prestigeplanner.event.lifecycle.poll-delay-ms:3600000}",
            initialDelayString = "${prestigeplanner.event.lifecycle.initial-delay-ms:10000}")
    @Transactional
    public void completeElapsedEvents() {
        events.completeElapsedEvents(Instant.now());
    }
}
