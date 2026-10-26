package com.prestigeplanner.payment.dto.request;

import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import java.math.BigDecimal;
import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PaymentAuthorizationRequest {
    @NotNull private UUID registrationId;
    @NotNull private UUID userId;
    private UUID eventId;
    private UUID organizerId;
    @NotNull private BigDecimal amount;
    private String description;
    /**
     * Which gateway to charge through. Required: the service no longer falls back to the sandbox when it
     * is absent, because that fallback put real bookings through a gateway that does not exist.
     */
    @NotNull 
    private String provider;
}
