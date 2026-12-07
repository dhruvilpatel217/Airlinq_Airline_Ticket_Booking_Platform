package com.airlinq.paymentservice.client.dto;

import java.math.BigDecimal;

/** paymentId is OUR payment ref: stable across retries, so booking-service can dedupe confirms. */
public record ConfirmBookingCommand(String paymentId, BigDecimal amount) {
}
