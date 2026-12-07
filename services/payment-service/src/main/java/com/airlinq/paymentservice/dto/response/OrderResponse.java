package com.airlinq.paymentservice.dto.response;

import com.airlinq.paymentservice.enums.PaymentStatus;

import java.math.BigDecimal;

/** Everything the browser needs to open Razorpay checkout (key id is public; the secret never leaves the server). */
public record OrderResponse(String paymentRef, String bookingRef, String gateway, String gatewayKeyId,
                            String gatewayOrderId, BigDecimal amount, Long amountMinor, String currency,
                            PaymentStatus status) {
}
