package com.airlinq.bookingservice.service;

import com.airlinq.bookingservice.dto.response.BookingResponse;
import com.airlinq.bookingservice.dto.response.BookingSummaryResponse;
import com.airlinq.bookingservice.dto.response.PaymentViewResponse;
import com.airlinq.bookingservice.entity.Booking;

public final class BookingMapper {
    private BookingMapper() {
    }

    public static BookingResponse toResponse(Booking b) {
        return new BookingResponse(b.getBookingRef(), b.getStatus(), b.getFlightInstanceId(), b.getFlightNumber(),
                b.getDepartureUtc(), b.getCabinClass(), b.getFareType(), b.getCurrency(), b.getTotalAmount(),
                b.getPassengerCount(),
                b.getPassengers().stream().map(p -> new BookingResponse.Passenger(p.getFirstName(), p.getLastName(),
                        p.getPassengerType(), p.getSeatNumber())).toList(),
                b.getContactEmail(), b.getContactPhone(), b.getExpiresAt(), b.getConfirmedAt(), b.getCancelledAt(),
                b.getFailureReason(), b.isRefundRequired(), b.getCreatedAt());
    }

    public static BookingSummaryResponse toSummary(Booking b) {
        return new BookingSummaryResponse(b.getBookingRef(), b.getStatus(), b.getFlightNumber(), b.getDepartureUtc(),
                b.getCabinClass(), b.getTotalAmount(), b.getCurrency(), b.getPassengerCount(), b.getCreatedAt());
    }

    public static PaymentViewResponse toPaymentView(Booking b) {
        return new PaymentViewResponse(b.getBookingRef(), b.getUserId(), b.getStatus(), b.getTotalAmount(),
                b.getCurrency(), b.getExpiresAt(), b.getPaymentId(), b.isRefundRequired());
    }
}
