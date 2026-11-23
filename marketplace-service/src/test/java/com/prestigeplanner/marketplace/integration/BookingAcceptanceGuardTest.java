package com.prestigeplanner.marketplace.integration;
import com.prestigeplanner.marketplace.entity.ServiceBooking;
import com.prestigeplanner.marketplace.repository.ServiceBookingRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import java.time.Instant;
import static org.junit.jupiter.api.Assertions.*;
@DataJpaTest
class BookingAcceptanceGuardTest {
    @Autowired ServiceBookingRepository bookings;
    private ServiceBooking booking(String id, String status) {
        return bookings.saveAndFlush(ServiceBooking.builder().id(id).serviceId("S").serviceName("service").organizerId("O").status(status).build());
    }
    @Test void completionAndResponsesAreGuardedAtDeadline() {
        Instant now = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS); Instant deadline = now.plusSeconds(3600);
        booking("B", "CONFIRMED");
        assertEquals(1, bookings.complete("B", now, deadline));
        assertEquals(0, bookings.complete("B", now, deadline));
        assertEquals(0, bookings.respond("B", "other", now, "WORK_ACCEPTED", now, null, null));
        assertEquals(0, bookings.respond("B", "O", deadline.plusSeconds(1), "WORK_ACCEPTED", now, null, null));
        assertEquals(0, bookings.respond("B", "O", deadline.plusSeconds(1), "DISPUTED", null, "reason", now));
        assertEquals(1, bookings.respond("B", "O", deadline, "DISPUTED", null, "reason", now));
        assertEquals(0, bookings.respond("B", "O", now, "WORK_ACCEPTED", now, null, null));
        assertEquals("reason", bookings.findById("B").orElseThrow().getDisputeReason());
    }
    @Test void organizerCanAcceptBeforeDeadlineOnce() {
        Instant now = Instant.now();
        booking("accepted", "IN_PROGRESS");
        assertEquals(1, bookings.complete("accepted", now, now.plusSeconds(60)));
        assertEquals(1, bookings.respond("accepted", "O", now, "WORK_ACCEPTED", now, null, null));
        assertEquals(0, bookings.respond("accepted", "O", now, "DISPUTED", null, "reason", now));
        ServiceBooking result = bookings.findById("accepted").orElseThrow();
        assertEquals("WORK_ACCEPTED", result.getStatus());
        assertEquals(Boolean.FALSE, result.getAutoAccepted());
    }
    @Test void expiryIsOnceAndLeavesConfirmedAlone() {
        Instant now = Instant.now(); booking("unpaid", "REQUESTED"); booking("paid", "CONFIRMED");
        assertEquals(1, bookings.expire("unpaid", now, "reason"));
        assertEquals(0, bookings.expire("unpaid", now, "reason"));
        assertEquals(0, bookings.expire("paid", now, "reason"));
        assertEquals("SYSTEM", bookings.findById("unpaid").orElseThrow().getCancelledBy());
        assertEquals("CONFIRMED", bookings.findById("paid").orElseThrow().getStatus());
    }
}
