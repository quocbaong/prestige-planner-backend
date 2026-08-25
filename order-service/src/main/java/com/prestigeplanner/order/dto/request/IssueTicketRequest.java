package com.prestigeplanner.order.dto.request;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;
import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class IssueTicketRequest {
    private UUID registrationId;

    private UUID eventId;

    private UUID attendeeId;

    private String holderName;

    private String holderEmail;

    private String holderPhone;

    private List<TicketSelectionRequest> tickets;

    private Boolean confirmed;
}
