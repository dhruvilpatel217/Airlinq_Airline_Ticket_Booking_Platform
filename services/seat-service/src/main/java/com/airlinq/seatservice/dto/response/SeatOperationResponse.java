package com.airlinq.seatservice.dto.response;

/** Result of confirm / release / cancel. {@code affectedSeats = 0} on an idempotent repeat. */
public record SeatOperationResponse(String holdRef, String operation, long affectedSeats) {
}
