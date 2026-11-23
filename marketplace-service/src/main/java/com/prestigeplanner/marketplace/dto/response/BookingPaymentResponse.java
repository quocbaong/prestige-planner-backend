package com.prestigeplanner.marketplace.dto.response;

public record BookingPaymentResponse(String bookingId, String paymentId, String paymentUrl,
                                     Long amount, String status) { }
