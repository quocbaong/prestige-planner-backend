package com.prestigeplanner.event.unit;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.prestigeplanner.event.client.TicketCatalogSnapshot;

import org.junit.jupiter.api.Test;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;

import java.time.Instant;
import java.util.UUID;

/**
 * Guards the wire contract on the Publish Event path.
 *
 * Producer: ticket-service {@code TicketInternalController.eventTicketTypes} (GET
 * {@code /api/v1/internal/event-compatibility/events/{eventId}/ticket-types}) returns
 * {@code List<TicketTypeResponse>} (JSON array).
 * Consumer: event-service {@code TicketCatalogPort.snapshots} deserializes
 * {@code TicketCatalogSnapshot[]}.
 *
 * The two DTOs live in different services and are free to drift. Jackson is configured to
 * ignore unknown properties, so a renamed field does not fail loudly - it silently binds
 * null. This test pins every field the consumer relies on.
 */
class TicketCatalogContractTest {

    /** Mirrors the ObjectMapper Spring Boot uses for RestClient message conversion. */
    private final ObjectMapper mapper = Jackson2ObjectMapperBuilder.json().build();

    @Test
    void bindsTicketTypeResponseArrayIncludingActiveFlag() throws Exception {
        UUID id = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();
        String body = "[{"
                + "\"id\":\"" + id + "\","
                + "\"eventId\":\"" + eventId + "\","
                + "\"name\":\"Standard\","
                + "\"description\":null,"
                + "\"price\":0,"
                + "\"totalQuantity\":100,"
                + "\"soldQuantity\":0,"
                + "\"maxPerOrder\":5,"
                + "\"saleStartDate\":\"2026-10-01T00:00:00Z\","
                + "\"saleEndDate\":\"2026-11-01T00:00:00Z\","
                + "\"isActive\":false,"
                + "\"createdAt\":\"2026-09-26T10:00:00Z\","
                + "\"updatedAt\":\"2026-09-26T10:00:00Z\""
                + "}]";

        TicketCatalogSnapshot[] snapshots = mapper.readValue(body, TicketCatalogSnapshot[].class);

        assertThat(snapshots).hasSize(1);
        TicketCatalogSnapshot snapshot = snapshots[0];
        assertThat(snapshot.getId()).isEqualTo(id);
        assertThat(snapshot.getName()).isEqualTo("Standard");
        assertThat(snapshot.getTotalQuantity()).isEqualTo(100);
        assertThat(snapshot.getUpdatedAt()).isNotNull();
        // The sale window drives bookingAvailability() in the frontend; dropping it makes a
        // ticket whose sale has not opened yet look bookable.
        assertThat(snapshot.getSaleStartDate()).isEqualTo(Instant.parse("2026-10-01T00:00:00Z"));
        assertThat(snapshot.getSaleEndDate()).isEqualTo(Instant.parse("2026-11-01T00:00:00Z"));
        // The producer sends `isActive`; the consumer field is `active`. If these drift
        // again the snapshot carries null and upsertTicketProjection defaults it to true,
        // which reports an inactive ticket type as on sale.
        assertThat(snapshot.getActive()).isNotNull();
        assertThat(snapshot.getActive()).isFalse();
    }
}
