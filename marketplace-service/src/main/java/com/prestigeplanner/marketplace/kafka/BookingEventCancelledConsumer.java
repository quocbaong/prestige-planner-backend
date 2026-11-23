package com.prestigeplanner.marketplace.kafka;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.marketplace.repository.ServiceBookingRepository;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

@Component
public class BookingEventCancelledConsumer {
    private final ObjectMapper json;
    private final ServiceBookingRepository bookings;
    private final com.prestigeplanner.marketplace.service.BookingLinkCancellationService linkCancellations;

    public BookingEventCancelledConsumer(ObjectMapper json, ServiceBookingRepository bookings, com.prestigeplanner.marketplace.service.BookingLinkCancellationService linkCancellations) {
        this.json = json;
        this.bookings = bookings;
        this.linkCancellations = linkCancellations;
    }

    @KafkaListener(topics = "${EVENT_EVENTS_TOPIC:prestige-planner.event.events.v1}",
            groupId = "marketplace-service-events-v1")
    @Transactional
    public void consume(String raw) throws Exception {
        var event = json.readTree(raw);
        if (!"EventCancelled".equals(event.path("eventType").asText())) return;
        String eventId = event.path("payload").path("eventId").asText("");
        if (eventId.isBlank()) throw new IllegalArgumentException("Thiếu mã sự kiện bị hủy");
        var candidates = bookings.findByEventIdOrderByCreatedAtDesc(eventId);
        candidates.forEach(linkCancellations::reserveDepositId);
        bookings.cancelForEvent(eventId, Instant.now());
        candidates.stream().filter(b -> java.util.Set.of("REQUESTED", "ACCEPTED", "CONFIRMED", "IN_PROGRESS").contains(b.getStatus())).forEach(linkCancellations::afterCommit);
    }
}
