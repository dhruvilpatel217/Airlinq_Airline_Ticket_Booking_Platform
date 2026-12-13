package com.airlinq.bookingservice.service;

import com.airlinq.bookingservice.dto.request.ConfirmBookingRequest;
import com.airlinq.bookingservice.dto.response.BookingResponse;
import com.airlinq.bookingservice.dto.response.PaymentViewResponse;

public interface BookingConfirmationService {
    PaymentViewResponse getForPayment(String bookingRef);

    BookingResponse confirm(String bookingRef, ConfirmBookingRequest request);
}
