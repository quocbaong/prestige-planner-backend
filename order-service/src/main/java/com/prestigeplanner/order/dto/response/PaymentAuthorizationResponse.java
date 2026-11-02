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

    private String qrCode;

    private String accountNumber;

    private String accountName;

    private String bin;

    private Long amount;

    private String description;

    private Long orderCode;

    private Long expiredAt;

    public PaymentAuthorizationResponse(String paymentId, String status, String paymentUrl, String message) {
        this(paymentId, status, paymentUrl, message, null, null, null, null, null, null, null, null);
    }
}
