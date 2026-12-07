package com.airlinq.bookingservice.service;

import com.airlinq.bookingservice.dto.request.CreateBookingRequest;
import com.airlinq.bookingservice.dto.response.BookingResponse;
import com.airlinq.bookingservice.dto.response.BookingSummaryResponse;
import com.airlinq.bookingservice.dto.response.PageResponse;

public interface BookingService {
    /** @return created = false when this was an idempotent replay of an earlier identical request */
    CreateResult create(String idempotencyKey, CreateBookingRequest request);

    BookingResponse getByRef(String bookingRef);

    PageResponse<BookingSummaryResponse> getMyBookings(int page, int size);

    BookingResponse cancel(String bookingRef);

    record CreateResult(boolean created, BookingResponse booking) {
    }
}
