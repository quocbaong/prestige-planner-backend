package com.prestigeplanner.payment.provider;

public record PaymentAuthorization(String paymentId, String status, String paymentUrl, String message) {}
