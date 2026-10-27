package com.prestigeplanner.payment.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * The result of asking the payment service to close a registration's payment link.
 *
 * <p>The order service needs to distinguish a link that was really cancelled from one the gateway
 * already settled: the second case still has to end in a refund for an order that is no longer
 * payable.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PaymentCancellationResponse {
    private String status;
    private String message;
}
