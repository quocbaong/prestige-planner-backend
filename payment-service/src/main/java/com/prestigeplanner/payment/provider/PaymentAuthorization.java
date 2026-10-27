package com.prestigeplanner.payment.provider;

public record PaymentAuthorization(
        String paymentId,
        String status,
        String paymentUrl,
        String message,
        String qrCode,
        String accountNumber,
        String accountName,
        String bin,
        Long amount,
        String description,
        Long orderCode,
        Long expiredAt) {

    public PaymentAuthorization(String paymentId, String status, String paymentUrl, String message) {
        this(paymentId, status, paymentUrl, message, null, null, null, null, null, null, null, null);
    }
}
