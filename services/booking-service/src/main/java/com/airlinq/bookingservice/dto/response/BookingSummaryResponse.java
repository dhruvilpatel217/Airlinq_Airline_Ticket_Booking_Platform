package com.airlinq.bookingservice.dto.response;

import com.airlinq.bookingservice.enums.BookingStatus;

import java.math.BigDecimal;
import java.time.Instant;

/** List view: no passengers, so a page of bookings is one query (no N+1, no collection paging). */
public record BookingSummaryResponse(String bookingRef, BookingStatus status, String flightNumber, Instant departureUtc,
                                     String cabinClass, BigDecimal totalAmount, String currency,
                                     Integer passengerCount, Instant createdAt) {
}
