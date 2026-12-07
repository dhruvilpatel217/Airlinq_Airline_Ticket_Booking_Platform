package com.airlinq.paymentservice.dto.response;

import com.airlinq.paymentservice.enums.BookingOutcome;
import com.airlinq.paymentservice.enums.PaymentStatus;

import java.math.BigDecimal;
import java.time.Instant;

public record PaymentResponse(String paymentRef, String bookingRef, PaymentStatus status, BookingOutcome bookingOutcome,
                              BigDecimal amount, String currency, String gateway, String gatewayOrderId,
                              String gatewayPaymentId, String refundId, String failureReason,
                              Instant capturedAt, Instant refundedAt, Instant createdAt) {
}
