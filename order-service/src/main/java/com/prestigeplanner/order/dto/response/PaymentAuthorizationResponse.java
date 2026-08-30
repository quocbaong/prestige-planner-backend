package com.prestigeplanner.order.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PaymentAuthorizationResponse {
    private String paymentId;

    private String status;

    private String paymentUrl;

    private String message;
}
