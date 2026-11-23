package com.prestigeplanner.payment.dto.request;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import com.fasterxml.jackson.annotation.JsonIgnore;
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
    @Builder.Default
    @Pattern(regexp = "TICKET_ORDER|SERVICE_BOOKING")
    private String purpose = "TICKET_ORDER";
    @Builder.Default
    @Pattern(regexp = "ORGANIZER|VENDOR")
    private String payeeType = "ORGANIZER";
    private UUID vendorId;
    @Size(max = 64)
    private String bookingId;
    @Pattern(regexp = "DEPOSIT|SHORTFALL")
    private String paymentKind;

    @JsonIgnore
    @AssertTrue(message = "Thanh to\u00e1n d\u1ecbch v\u1ee5 c\u1ea7n m\u00e3 \u0111\u01a1n thu\u00ea, nh\u00e0 cung c\u1ea5p v\u00e0 lo\u1ea1i thanh to\u00e1n")
    public boolean isBookingPaymentValid() {
        return !"SERVICE_BOOKING".equals(purpose)
                || (bookingId != null && !bookingId.isBlank() && vendorId != null && paymentKind != null);
    }

}
