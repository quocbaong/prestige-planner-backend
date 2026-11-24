package com.prestigeplanner.ticket.unit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import com.prestigeplanner.ticket.repository.*;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class TicketReportRowMappingTest {
    @Test
    void mapsRegistrationAndCheckInState() {
        TicketRepository tickets = mock(TicketRepository.class);
        TicketReportRowProjection row = mock(TicketReportRowProjection.class);
        UUID eventId = UUID.randomUUID();
        UUID registrationId = UUID.randomUUID();
        Instant checkedInAt = Instant.parse("2026-11-24T10:00:00Z");
        when(tickets.findRowsByEventId(eventId)).thenReturn(List.of(row));
        when(row.getRegistrationId()).thenReturn(registrationId);
        when(row.getStatus()).thenReturn("USED");
        when(row.getCheckedInAt()).thenReturn(checkedInAt);

        var repository = new TicketRepositoryCustomImpl(tickets, mock(TicketTypeRepository.class),
                mock(TicketIssuanceRepository.class), mock(QrCodeRepository.class));
        var result = repository.ticketsByEvent(eventId).get(0);
        assertThat(result.registrationId()).isEqualTo(registrationId);
        assertThat(result.status()).isEqualTo("USED");
        assertThat(result.checkedInAt()).isEqualTo(checkedInAt);
    }
}
