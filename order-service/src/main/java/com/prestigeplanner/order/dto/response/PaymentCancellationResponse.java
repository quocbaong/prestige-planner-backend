package com.prestigeplanner.order.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * What the payment service reports after order-service asks it to close a payment link.
 *
 * <p>{@code PAID}, {@code NEEDS_REVIEW} and {@code AMOUNT_MISMATCH} all mean money may already be at
 * the gateway for an order that is no longer payable; that is a refund, not a successful cancellation.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PaymentCancellationResponse {
    private String status;
    private String message;
}
