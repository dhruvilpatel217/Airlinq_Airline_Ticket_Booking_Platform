package com.airlinq.paymentservice.client.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.math.BigDecimal;
import java.time.Instant;

/** booking-service internal view: what is owed, by whom, until when. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record BookingView(String bookingRef, Long userId, String status, BigDecimal totalAmount, String currency,
                          Instant expiresAt, String paymentId, boolean refundRequired) {
}
