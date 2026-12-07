package com.airlinq.bookingservice.dto.response;

import com.airlinq.bookingservice.enums.BookingStatus;
import com.airlinq.bookingservice.enums.PassengerType;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

public record BookingResponse(
        String bookingRef,
        BookingStatus status,
        Long flightInstanceId,
        String flightNumber,
        Instant departureUtc,
        String cabinClass,
        String fareType,
        String currency,
        BigDecimal totalAmount,
        Integer passengerCount,
        List<Passenger> passengers,
        String contactEmail,
        String contactPhone,
        Instant expiresAt,
        Instant confirmedAt,
        Instant cancelledAt,
        String failureReason,
        boolean refundRequired,
        Instant createdAt
) {
    public record Passenger(String firstName, String lastName, PassengerType passengerType, String seatNumber) {
    }
}
