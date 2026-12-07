package com.airlinq.bookingservice.dto.response;

import com.airlinq.bookingservice.enums.BookingStatus;

import java.math.BigDecimal;
import java.time.Instant;

/** What payment-service needs to create a payment order for a booking (internal API). */
public record PaymentViewResponse(String bookingRef, Long userId, BookingStatus status, BigDecimal totalAmount,
                                  String currency, Instant expiresAt, String paymentId, boolean refundRequired) {
}
