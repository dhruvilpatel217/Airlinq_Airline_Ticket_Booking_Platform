package com.airlinq.bookingservice.service;

import com.airlinq.bookingservice.dto.request.CreateBookingRequest;
import com.airlinq.bookingservice.dto.response.BookingResponse;
import com.airlinq.bookingservice.dto.response.BookingSummaryResponse;
import com.airlinq.bookingservice.dto.response.PageResponse;
import lombok.AllArgsConstructor;
import lombok.Getter;

public interface BookingService {
    CreateResult create(String idempotencyKey, CreateBookingRequest request);

    BookingResponse getByRef(String bookingRef);

    PageResponse<BookingSummaryResponse> getMyBookings(int page, int size);

    BookingResponse cancel(String bookingRef);

    @Getter
    @AllArgsConstructor
    class CreateResult {
        private final boolean created;
        private final BookingResponse booking;
    }
}
