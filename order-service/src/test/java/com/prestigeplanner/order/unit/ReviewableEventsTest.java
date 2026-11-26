package com.prestigeplanner.order.unit;

import com.prestigeplanner.order.controller.RegistrationController;
import com.prestigeplanner.order.dto.response.OrderTicketItemResponse;
import com.prestigeplanner.order.dto.response.RegistrationDetailResponse;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class ReviewableEventsTest {
    private static final Instant NOW = Instant.parse("2026-11-26T06:00:00Z");

    @Test
    void endedOrCheckedInConfirmedEventsAreReviewableOncePerEventNewestFirst() {
        UUID ended = UUID.randomUUID(), live = UUID.randomUUID(), future = UUID.randomUUID();
        Instant checkIn = Instant.parse("2026-11-26T05:31:00Z");
        List<RegistrationDetailResponse> mine = List.of(
                reg(ended, "CONFIRMED", "2026-11-20T10:00:00Z", "2026-11-20T13:00:00Z", null),
                reg(ended, "CONFIRMED", "2026-11-20T10:00:00Z", "2026-11-20T13:00:00Z", null),
                reg(live, "CONFIRMED", "2026-11-26T05:30:00Z", "2026-11-26T08:30:00Z", checkIn),
                reg(future, "CONFIRMED", "2026-12-20T10:00:00Z", "2026-12-20T13:00:00Z", null),
                reg(UUID.randomUUID(), "CANCELLED", "2026-11-01T10:00:00Z", "2026-11-01T13:00:00Z", null),
                reg(UUID.randomUUID(), "PENDING_PAYMENT", "2026-11-02T10:00:00Z", "2026-11-02T13:00:00Z", null));

        List<RegistrationController.ReviewableEvent> result = RegistrationController.reviewable(mine, NOW);

        assertThat(result).extracting(RegistrationController.ReviewableEvent::eventId)
                .containsExactly(live, ended);
        assertThat(result.get(0).attendedAt()).isEqualTo(checkIn);
        assertThat(result.get(1).attendedAt()).isEqualTo(Instant.parse("2026-11-20T13:00:00Z"));
        assertThat(result.get(1).eventTitle()).isEqualTo("Event " + ended);
    }

    private static RegistrationDetailResponse reg(UUID eventId, String status, String start, String end,
                                                  Instant checkedInAt) {
        RegistrationDetailResponse r = new RegistrationDetailResponse();
        r.setId(UUID.randomUUID());
        r.setEventId(eventId);
        r.setEventTitle("Event " + eventId);
        r.setEventVenue("Venue");
        r.setEventBannerUrl("https://img/banner.png");
        r.setStatus(status);
        r.setEventStartDate(Instant.parse(start));
        r.setEventEndDate(Instant.parse(end));
        OrderTicketItemResponse t = new OrderTicketItemResponse();
        t.setCheckedInAt(checkedInAt);
        r.setTickets(List.of(t));
        return r;
    }
}
