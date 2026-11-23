package com.prestigeplanner.marketplace.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.marketplace.entity.ServiceBooking;
import com.prestigeplanner.marketplace.kafka.BookingEventCancelledConsumer;
import com.prestigeplanner.marketplace.repository.ServiceBookingRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.test.context.TestPropertySource;

import java.time.Instant;
import java.util.LinkedHashMap;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@DataJpaTest
@TestPropertySource(properties = "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.H2Dialect")
class BookingEventCancelledTest {
    @Autowired private ServiceBookingRepository bookings;
    private static final String EVENT = """
            {"eventType":"EventCancelled","payload":{"eventId":"event-1"}}
            """;

    @Test
    void guardedCancellationOnlyChangesEligibleBookingsOnce() throws Exception {
        String[] states = {"REQUESTED", "ACCEPTED", "CONFIRMED", "IN_PROGRESS", "COMPLETED",
                "WORK_ACCEPTED", "DISPUTED", "REFUNDED", "CANCELLED"};
        Instant original = Instant.parse("2026-01-01T00:00:00Z");
        for (String state : states) {
            bookings.save(ServiceBooking.builder().id(state).serviceId("service").serviceName("Service")
                    .eventId("event-1").status(state)
                    .cancelledAt("CANCELLED".equals(state) ? original : null)
                    .cancelledBy("CANCELLED".equals(state) ? "VENDOR" : null).build());
        }
        bookings.save(ServiceBooking.builder().id("other-event").serviceId("service").serviceName("Service")
                .eventId("event-2").status("CONFIRMED").build());
        var consumer = new BookingEventCancelledConsumer(new ObjectMapper(), bookings, mock(com.prestigeplanner.marketplace.service.BookingLinkCancellationService.class));
        consumer.consume(EVENT);
        var times = new LinkedHashMap<String, Instant>();
        for (int i = 0; i < states.length; i++) {
            var booking = bookings.findById(states[i]).orElseThrow();
            assertEquals(i < 4 ? "CANCELLED" : states[i], booking.getStatus());
            assertEquals(i < 4 ? "EVENT" : (i == 8 ? "VENDOR" : null), booking.getCancelledBy());
            if (i < 4) assertNotNull(booking.getCancelledAt());
            else assertEquals(i == 8 ? original : null, booking.getCancelledAt());
            times.put(states[i], booking.getCancelledAt());
        }
        assertEquals("CONFIRMED", bookings.findById("other-event").orElseThrow().getStatus());
        consumer.consume(EVENT);
        times.forEach((id, time) -> assertEquals(time, bookings.findById(id).orElseThrow().getCancelledAt()));
        assertEquals(0, bookings.cancelForEvent("event-1", Instant.now()));
    }

    @Test
    void ignoresOtherTypesAndRejectsMissingEventId() throws Exception {
        var repository = mock(ServiceBookingRepository.class);
        var consumer = new BookingEventCancelledConsumer(new ObjectMapper(), repository, mock(com.prestigeplanner.marketplace.service.BookingLinkCancellationService.class));
        consumer.consume("{\"eventType\":\"EventCompleted\",\"payload\":{\"eventId\":\"event-1\"}}");
        assertThrows(IllegalArgumentException.class,
                () -> consumer.consume("{\"eventType\":\"EventCancelled\",\"payload\":{}}"));
        verifyNoInteractions(repository);
    }
}
