package com.prestigeplanner.ticket.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PendingQrTicketResponse {
    private UUID ticketId;

    private UUID eventId;

    private String ticketCode;
}
