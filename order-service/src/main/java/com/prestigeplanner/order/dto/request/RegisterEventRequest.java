package com.prestigeplanner.order.dto.request;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RegisterEventRequest {
    private List<TicketSelectionRequest> tickets;

    private String couponCode;

    private String notes;
}
