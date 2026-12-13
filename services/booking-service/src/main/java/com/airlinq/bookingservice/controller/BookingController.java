package com.airlinq.bookingservice.controller;

import com.airlinq.bookingservice.dto.request.CreateBookingRequest;
import com.airlinq.bookingservice.dto.response.BookingResponse;
import com.airlinq.bookingservice.dto.response.BookingSummaryResponse;
import com.airlinq.bookingservice.dto.response.PageResponse;
import com.airlinq.bookingservice.service.BookingService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/bookings")
public class BookingController {
    private final BookingService bookingService;

    public BookingController(BookingService bookingService) { this.bookingService = bookingService; }

    @PostMapping
    public ResponseEntity<BookingResponse> create(@RequestHeader("Idempotency-Key") String idempotencyKey,
                                                  @Valid @RequestBody CreateBookingRequest request) {
        BookingService.CreateResult result = bookingService.create(idempotencyKey, request);
        if (result.isCreated()) return ResponseEntity.status(HttpStatus.CREATED).body(result.getBooking());
        return ResponseEntity.ok().header("Idempotent-Replayed", "true").body(result.getBooking());
    }

    @GetMapping("/my")
    public PageResponse<BookingSummaryResponse> myBookings(@RequestParam(defaultValue = "0") int page,
                                                           @RequestParam(defaultValue = "10") int size) {
        return bookingService.getMyBookings(page, size);
    }

    @GetMapping("/{bookingRef}")
    public BookingResponse get(@PathVariable String bookingRef) { return bookingService.getByRef(bookingRef); }

    @PostMapping("/{bookingRef}/cancel")
    public BookingResponse cancel(@PathVariable String bookingRef) { return bookingService.cancel(bookingRef); }
}
