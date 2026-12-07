package com.airlinq.bookingservice.service;

import com.airlinq.bookingservice.dto.request.ConfirmBookingRequest;
import com.airlinq.bookingservice.dto.response.BookingResponse;
import com.airlinq.bookingservice.dto.response.PaymentViewResponse;

/** Internal API used by payment-service. */
public interface BookingConfirmationService {
    PaymentViewResponse getForPayment(String bookingRef);

    /**
     * Idempotent: confirming twice with the same paymentId returns the same result. Throws
     * RefundRequiredException when the money must go back (seats lost, booking cancelled meanwhile,
     * amount mismatch, or a second payment for an already confirmed booking).
     */
    BookingResponse confirm(String bookingRef, ConfirmBookingRequest request);
}
