package com.airlinq.bookingservice.service;

import com.airlinq.bookingservice.dto.response.BookingResponse;
import com.airlinq.bookingservice.dto.response.BookingSummaryResponse;
import com.airlinq.bookingservice.dto.response.PaymentViewResponse;
import com.airlinq.bookingservice.entity.Booking;

public final class BookingMapper {
    private BookingMapper() {
    }

    public static BookingResponse toResponse(Booking b) {
        return BookingResponse.builder()
                .bookingRef(b.getBookingRef())
                .status(b.getStatus())
                .flightInstanceId(b.getFlightInstanceId())
                .flightNumber(b.getFlightNumber())
                .departureUtc(b.getDepartureUtc())
                .cabinClass(b.getCabinClass())
                .fareType(b.getFareType())
                .currency(b.getCurrency())
                .totalAmount(b.getTotalAmount())
                .passengerCount(b.getPassengerCount())
                .passengers(b.getPassengers().stream().map(p -> BookingResponse.Passenger.builder()
                        .firstName(p.getFirstName())
                        .lastName(p.getLastName())
                        .passengerType(p.getPassengerType())
                        .seatNumber(p.getSeatNumber())
                        .build()).toList())
                .contactEmail(b.getContactEmail())
                .contactPhone(b.getContactPhone())
                .expiresAt(b.getExpiresAt())
                .confirmedAt(b.getConfirmedAt())
                .cancelledAt(b.getCancelledAt())
                .failureReason(b.getFailureReason())
                .refundRequired(b.isRefundRequired())
                .createdAt(b.getCreatedAt())
                .build();
    }

    public static BookingSummaryResponse toSummary(Booking b) {
        return BookingSummaryResponse.builder()
                .bookingRef(b.getBookingRef())
                .status(b.getStatus())
                .flightNumber(b.getFlightNumber())
                .departureUtc(b.getDepartureUtc())
                .cabinClass(b.getCabinClass())
                .totalAmount(b.getTotalAmount())
                .currency(b.getCurrency())
                .passengerCount(b.getPassengerCount())
                .createdAt(b.getCreatedAt())
                .build();
    }

    public static PaymentViewResponse toPaymentView(Booking b) {
        return PaymentViewResponse.builder()
                .bookingRef(b.getBookingRef())
                .userId(b.getUserId())
                .status(b.getStatus())
                .totalAmount(b.getTotalAmount())
                .currency(b.getCurrency())
                .expiresAt(b.getExpiresAt())
                .paymentId(b.getPaymentId())
                .refundRequired(b.isRefundRequired())
                .build();
    }
}
